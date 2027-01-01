/*
 * Copyright 2026-Present Brian Engert <lart2150@gmail.com>.
 *
 * This file is part of kmttg package.
 *
 * kmttg is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this project.  If not, see <http://www.gnu.org/licenses/>.
 */
package com.tivo.kmttg.push;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.tivo.kmttg.JSON.JSONArray;
import com.tivo.kmttg.JSON.JSONException;
import com.tivo.kmttg.JSON.JSONObject;
import com.tivo.kmttg.rpc.Remote;

/**
 * Finds the TiVo ids of a show or movie by asking a TiVo. Two steps: a title
 * gives collections (a series or a movie), a collection gives its contents
 * (the episodes, or the movie itself). A title alone is often not enough, as
 * "Father Brown" is more than one series, so {@link #lookup} goes by which of
 * them holds the episode.
 *
 * With bodyId the TiVo leaves out what is not shown in its region, such as
 * foreign copies of a series, so the search without it is only a fallback.
 * unifiedItemSearch needs it: "Required field not set: text" otherwise.
 */
public class IdSearch {
   private static final int PAGE = 50;
   private static final int MAX_EPISODES = 1000;   // of one season
   private static final int MAX_TITLES = 40;
   // Not tivo:cl.ts.123, which are streaming offers without a guide id
   private static final Pattern COLLECTION = Pattern.compile("tivo:cl\\.(\\d{1,10})");
   private static final Pattern CONTENT = Pattern.compile("tivo:ct\\.(\\d{1,10})");

   /** A series or movie. */
   public static class Title {
      public String collectionId = "", title = "", description = "";
      public boolean movie = false;
      public int year = 0;
      /** The TiVo has recordings of it. Only looked up to settle a tie. */
      public boolean onTivo = false;
      /** The TiVo gives it for exactly this title, not only as a similar one or through an episode. */
      public boolean listed = false;
   }

   /** An episode, a movie, or a series' entry for airings without episode data. */
   public static class Program {
      public Title parent;
      public String contentId = "", episodeTitle = "", description = "", airDate = "";
      public String seriesId = "", programId = "";
      public int season = -1, episode = -1, year = 0;
      public boolean isEpisode = false;
      /** How well it fits the file: see {@link IdSearch#score}. */
      public int score = 0;

      /** Take over the ids and everything the TiVo knows about the program. */
      public void applyTo(VideoInfo info) {
         info.title = parent.title;
         info.movie = parent.movie;
         info.seriesId = seriesId;
         info.programId = programId;
         info.year = parent.movie ? (year > 0 ? year : parent.year > 0 ? parent.year : info.year) : 0;
         info.episodeTitle = parent.movie ? "" : episodeTitle.isEmpty() && ! isEpisode ? info.episodeTitle : episodeTitle;
         if (parent.movie) {
            info.season = info.episode = -1;
         } else if (season >= 0 && episode >= 0) {
            info.season = season;
            info.episode = episode;
         }
         if (! airDate.isEmpty())
            info.airDate = airDate;
         if (! description.isEmpty())
            info.description = description;
      }
   }

   public static class Result {
      /** Everything the title could mean, best first. */
      public List<Title> titles = new ArrayList<Title>();
      /** The programs that fit the file, best first. */
      public List<Program> programs = new ArrayList<Program>();
      /** The one to propose, or null when the user has to choose. */
      public Program clear = null;
   }

   private final Remote remote;
   private final BooleanSupplier cancelled;
   /** Also find what the TiVo's own region does not have. */
   private boolean everywhere = false;

   public IdSearch(Remote remote, BooleanSupplier cancelled) {
      this.remote = remote;
      this.cancelled = cancelled;
   }

   /** Find the program a file holds. */
   public Result lookup(VideoInfo info) throws JSONException {
      everywhere = false;
      Result result = search(info);
      if (result.programs.isEmpty() && ! cancelled.getAsBoolean()) {
         everywhere = true;
         Result wider = search(info);
         if (! wider.programs.isEmpty() || result.titles.isEmpty())
            return wider;
         everywhere = false;
      }
      return result;
   }

   private void addBody(JSONObject json) throws JSONException {
      if (! everywhere)
         json.put("bodyId", remote.bodyId_get());
   }

   private Result search(VideoInfo info) throws JSONException {
      Result result = new Result();
      result.titles = findTitles(info.title);
      final String wanted = VideoInfo.normalize(info.title);
      result.titles.sort(Comparator.comparingInt((Title t) -> titleRank(t, wanted, info)));
      List<Title> candidates = new ArrayList<Title>();
      for (Title t : result.titles) {
         if (VideoInfo.normalize(t.title).equals(wanted) && t.movie == info.movie
               && ! (t.movie && info.year > 0 && t.year > 0 && Math.abs(t.year - info.year) > 1))
            candidates.add(t);
      }
      Map<String,Program> found = new LinkedHashMap<String,Program>();
      if (! candidates.isEmpty()) {
         if (info.movie)
            merge(found, firstPrograms(candidates));
         else if (info.hasEpisodeNumber())
            merge(found, findEpisode(candidates, info.season, info.episode));
      }
      // Guides renumber episodes and rename series, so also go by the episode's title
      if (! info.movie && ! info.episodeTitle.isEmpty() && ! cancelled.getAsBoolean()) {
         merge(found, findEpisodeTitle(info));
      }
      if (found.isEmpty() && ! candidates.isEmpty() && ! cancelled.getAsBoolean())
         merge(found, firstPrograms(candidates));
      for (Program p : found.values()) {
         for (Title t : candidates)
            p.parent.listed |= t.listed && t.collectionId.equals(p.parent.collectionId);
         p.score = score(p, info);
         if (p.score > 0)
            result.programs.add(p);
      }
      result.programs.sort(Comparator.comparingInt((Program p) -> -p.score).thenComparingInt(p -> -detail(p)));
      preferSeriesOnTivo(result.programs);
      if (! result.programs.isEmpty()) {
         Program best = result.programs.get(0);
         Program next = result.programs.size() > 1 ? result.programs.get(1) : null;
         boolean tie = next != null && tied(best, next) && best.parent.onTivo == next.parent.onTivo
            && best.parent.listed == next.parent.listed;
         if (! tie && best.score >= 4)
            result.clear = best;
      }
      return result;
   }

   private static void merge(Map<String,Program> found, List<Program> more) {
      for (Program p : more)
         found.putIfAbsent(p.contentId, p);
   }

   private static boolean tied(Program a, Program b) {
      return a.score == b.score && detail(a) == detail(b);
   }

   // The same episode can be in two series, such as a renamed one or a foreign copy: go by the one this TiVo has
   // recordings of, then by the one it lists under the title
   private void preferSeriesOnTivo(List<Program> programs) throws JSONException {
      int n = 1;
      while (n < programs.size() && n < 6 && tied(programs.get(0), programs.get(n)))
         n++;
      if (n == 1)
         return;
      List<Program> top = programs.subList(0, n);
      for (Program p : top) {
         JSONObject json = new JSONObject();
         json.put("bodyId", remote.bodyId_get());
         json.put("collectionId", p.parent.collectionId);
         json.put("state", new JSONArray("[\"complete\"]"));
         json.put("levelOfDetail", "low");
         json.put("count", 1);
         JSONObject reply = remote.Command("recordingSearch", json);
         p.parent.onTivo = reply != null && reply.has("recording");
      }
      top.sort(Comparator.comparingInt((Program p) -> (p.parent.onTivo ? 0 : 2) + (p.parent.listed ? 0 : 1)));
   }

   // At least half the words of the longer title are shared: "Miss Scarlet and the Duke on Masterpiece"
   // is also "Miss Scarlet on Masterpiece"
   static boolean similarTitle(String a, String b) {
      if (VideoInfo.normalize(a).equals(VideoInfo.normalize(b)))
         return true;
      Set<String> x = words(a), y = words(b), both = new HashSet<String>(x);
      both.retainAll(y);
      return ! both.isEmpty() && both.size() * 2 >= Math.max(x.size(), y.size());
   }

   private static Set<String> words(String s) {
      Set<String> set = new HashSet<String>();
      for (String w : s.trim().split("\\s+")) {
         w = VideoInfo.normalize(w);
         if (! w.isEmpty())
            set.add(w);
      }
      return set;
   }

   // Tells the real series from its copies, which often lack numbers and dates
   private static int detail(Program p) {
      return (p.season >= 0 && p.episode >= 0 ? 1 : 0) + (p.airDate.isEmpty() ? 0 : 1);
   }

   private static boolean sameEpisodeTitle(Program p, VideoInfo info) {
      String wanted = VideoInfo.normalize(info.episodeTitle);
      return ! wanted.isEmpty() && wanted.equals(VideoInfo.normalize(p.episodeTitle));
   }

   private static int titleRank(Title t, String wanted, VideoInfo info) {
      int rank = 0;
      if (! VideoInfo.normalize(t.title).equals(wanted))
         rank += 4;
      if (t.movie != info.movie)
         rank += 2;
      if (t.movie && info.year > 0 && t.year != info.year)
         rank += 1;
      return rank;
   }

   /**
    * 4 for the episode title, 3 for season and episode number, 2 for the air
    * date; a movie gets 4 for its year. An episode title in the file name that
    * is not the TiVo's counts against, since numbering differs between guides.
    */
   static int score(Program p, VideoInfo info) {
      if (p.parent.movie) {
         int y = p.year > 0 ? p.year : p.parent.year;
         return info.year > 0 && y == info.year ? 4 : 1;
      }
      // The series' own entry fits a recording that never had episode data
      if (! p.isEpisode && info.episodeTitle.isEmpty() && ! info.hasEpisodeNumber())
         return 1;
      int score = 0;
      if (! info.episodeTitle.isEmpty() && ! p.episodeTitle.isEmpty())
         score += sameEpisodeTitle(p, info) ? 4 : -2;
      if (info.hasEpisodeNumber() && p.season == info.season && p.episode == info.episode)
         score += 3;
      if (! info.airDate.isEmpty() && info.airDate.equals(p.airDate))
         score += 2;
      return score;
   }

   /** Collections with this title, then those that resemble it. */
   public List<Title> findTitles(String title) throws JSONException {
      Map<String,Title> found = new LinkedHashMap<String,Title>();
      if (title.trim().isEmpty())
         return new ArrayList<Title>();
      for (int offset = 0; offset < MAX_TITLES && ! cancelled.getAsBoolean(); ) {
         JSONObject json = new JSONObject();
         addBody(json);
         json.put("title", title);
         json.put("levelOfDetail", "medium");
         json.put("count", 20);
         json.put("offset", offset);
         JSONObject reply = remote.Command("collectionSearch", json);
         int n = addTitles(reply, "collection", found);
         offset += n;
         if (n == 0 || reply.optBoolean("isBottom"))
            break;
      }
      for (Title t : found.values())
         t.listed = true;
      if (! cancelled.getAsBoolean()) {
         // The exact search misses "Americas Test Kitchen", as file names have no apostrophes.
         addTitles(keywordSearch(title, "collection", 20), "unifiedItem", found);
      }
      return new ArrayList<Title>(found.values());
   }

   private JSONObject keywordSearch(String keyword, String type, int count) throws JSONException {
      JSONObject json = new JSONObject();
      json.put("bodyId", remote.bodyId_get());
      json.put("keyword", keyword);
      json.put("searchable", true);
      json.put("includeUnifiedItemType", new JSONArray("[\"" + type + "\"]"));
      json.put("levelOfDetail", "medium");
      json.put("count", count);
      return remote.Command("unifiedItemSearch", json);
   }

   private static Title readTitle(JSONObject j) {
      Title t = new Title();
      t.collectionId = j.optString("collectionId");
      t.title = j.optString("title");
      t.description = j.optString("collectionDescription", j.optString("description"));
      t.movie = j.optString("collectionType").equals("movie");
      t.year = j.optInt("movieYear", 0);
      return t;
   }

   // Returns how many entries the reply had, used or not
   private static int addTitles(JSONObject reply, String key, Map<String,Title> found) throws JSONException {
      if (reply == null || ! reply.has(key))
         return 0;
      JSONArray a = reply.getJSONArray(key);
      for (int i=0; i<a.length(); ++i) {
         JSONObject j = a.getJSONObject(i);
         String id = j.optString("collectionId");
         // The keyword search gives a movie as its content, without a collectionType
         boolean movie = j.optString("type").equals("content") && ! j.has("collectionType") && j.optInt("movieYear") > 0;
         if (! movie && ! "collection".equals(j.optString("type", "collection")) || ! COLLECTION.matcher(id).matches()
               || id.equals("tivo:cl.0") || found.containsKey(id))
            continue;
         Title t = readTitle(j);
         t.movie |= movie;
         found.put(id, t);
      }
      return a.length();
   }

   /** One episode by number, in any of these titles. */
   public List<Program> findEpisode(List<Title> titles, int season, int episode) throws JSONException {
      JSONObject json = contentRequest(titles);
      json.put("seasonNumber", season);
      json.put("episodeNum", episode);
      json.put("count", PAGE);
      Map<String,Program> found = new LinkedHashMap<String,Program>();
      addPrograms(remote.Command("contentSearch", json), titles, found);
      List<Program> list = new ArrayList<Program>(found.values());
      // A number that does not exist gets the whole series instead of nothing
      list.removeIf(p -> p.season != season || p.episode != episode);
      return list;
   }

   /** Episodes with the file's episode title, in series with a title like the file's. */
   private List<Program> findEpisodeTitle(VideoInfo info) throws JSONException {
      Map<String,Program> hits = new LinkedHashMap<String,Program>();
      addPrograms(keywordSearch(info.episodeTitle, "content", PAGE), null, hits);
      hits.values().removeIf(p -> ! sameEpisodeTitle(p, info) || ! similarTitle(p.parent.title, info.title));
      Map<String,Program> found = new LinkedHashMap<String,Program>();
      if (hits.isEmpty())
         return new ArrayList<Program>();
      // These entries lack isEpisode and have 1970 as their date, so get the real ones
      List<Title> titles = new ArrayList<Title>();
      JSONArray ids = new JSONArray();
      for (Program p : hits.values()) {
         titles.add(p.parent);
         ids.put(p.contentId);
      }
      JSONObject json = new JSONObject();
      addBody(json);
      json.put("contentId", ids);
      json.put("levelOfDetail", "medium");
      json.put("count", PAGE);
      addPrograms(remote.Command("contentSearch", json), titles, found);
      return new ArrayList<Program>(found.values());
   }

   /**
    * A movie itself, or some fifty programs of a series, with its entry for
    * airings without episode data. There is no more to get: the TiVo ignores
    * offset here and repeats the first page.
    */
   public List<Program> firstPrograms(List<Title> titles) throws JSONException {
      JSONObject json = contentRequest(titles);
      json.put("count", PAGE);
      Map<String,Program> found = new LinkedHashMap<String,Program>();
      addPrograms(remote.Command("contentSearch", json), titles, found);
      return new ArrayList<Program>(found.values());
   }

   /**
    * What a title of a {@link Result} holds, for the user to choose from. The
    * title can come from the wider search, so this also looks outside of the
    * TiVo's region if there is nothing in it.
    * @param season -1 for the first programs of any season
    */
   public List<Program> programs(Title title, int season) throws JSONException {
      everywhere = false;
      List<Program> list = season < 0 ? firstPrograms(Collections.singletonList(title)) : findSeason(title, season);
      if (list.isEmpty() && ! cancelled.getAsBoolean()) {
         everywhere = true;
         list = season < 0 ? firstPrograms(Collections.singletonList(title)) : findSeason(title, season);
         everywhere = false;
      }
      return list;
   }

   /** All episodes of one season. */
   public List<Program> findSeason(Title title, int season) throws JSONException {
      List<Title> titles = Collections.singletonList(title);
      Map<String,Program> found = new LinkedHashMap<String,Program>();
      for (int offset = 0; offset < MAX_EPISODES && ! cancelled.getAsBoolean(); ) {
         JSONObject json = contentRequest(titles);
         json.put("seasonNumber", season);
         json.put("count", PAGE);
         json.put("offset", offset);
         JSONObject reply = remote.Command("contentSearch", json);
         int before = found.size(), n = addPrograms(reply, titles, found);
         offset += n;
         // A page can come up short before the end, so that says nothing
         if (n == 0 || found.size() == before || reply.optBoolean("isBottom"))
            break;
      }
      List<Program> list = new ArrayList<Program>(found.values());
      list.removeIf(p -> p.season != season);
      list.sort(Comparator.comparingInt((Program p) -> p.episode));
      return list;
   }

   private JSONObject contentRequest(List<Title> titles) throws JSONException {
      JSONObject json = new JSONObject();
      addBody(json);
      JSONArray ids = new JSONArray();
      for (Title t : titles)
         ids.put(t.collectionId);
      json.put("collectionId", ids);
      json.put("levelOfDetail", "medium");
      return json;
   }

   // titles == null takes programs of any title. Returns how many entries the reply had, used or not.
   private static int addPrograms(JSONObject reply, List<Title> titles, Map<String,Program> found) throws JSONException {
      String key = titles == null ? "unifiedItem" : "content";
      if (reply == null || ! reply.has(key))
         return 0;
      JSONArray a = reply.getJSONArray(key);
      for (int i=0; i<a.length(); ++i) {
         JSONObject j = a.getJSONObject(i);
         Title t = titles == null ? readTitle(j) : null;
         for (int k=0; titles != null && k<titles.size(); ++k)
            if (titles.get(k).collectionId.equals(j.optString("collectionId")))
               t = titles.get(k);
         if (t == null)
            continue;
         Matcher cl = COLLECTION.matcher(t.collectionId), ct = CONTENT.matcher(j.optString("contentId"));
         if (! cl.matches() || ! ct.matches())
            continue;
         Program p = new Program();
         p.parent = t;
         p.contentId = ct.group();
         p.episodeTitle = j.optString("subtitle");
         p.description = j.optString("description");
         p.airDate = j.optString("originalAirdate");
         if (p.airDate.equals("1970-01-01"))
            p.airDate = "";
         p.year = j.optInt("movieYear", 0);
         p.isEpisode = j.optBoolean("isEpisode");
         p.season = j.optInt("seasonNumber", -1);
         JSONArray e = j.optJSONArray("episodeNum");
         if (e != null && e.length() > 0)
            p.episode = e.optInt(0, -1);
         // The number in the guide id is the number in the id we send
         String series = String.format("%010d", Long.parseLong(cl.group(1)));
         p.seriesId = (t.movie ? "MV" : "SH") + series;
         p.programId = (t.movie ? "MV" : p.isEpisode ? "EP" : "SH") + series + "-"
            + String.format("%010d", Long.parseLong(ct.group(1)));
         String partner = j.optString("partnerContentId").replaceFirst("^epgProvider:ct\\.", "");
         if (VideoInfo.validIds(p.seriesId, partner))
            p.programId = partner;
         found.putIfAbsent(p.contentId, p);
      }
      return a.length();
   }
}
