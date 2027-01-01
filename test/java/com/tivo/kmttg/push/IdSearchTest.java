package com.tivo.kmttg.push;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.tivo.kmttg.JSON.JSONArray;
import com.tivo.kmttg.JSON.JSONObject;
import com.tivo.kmttg.rpc.ReplayRemote;

/** The replies have the shapes a Bolt (21.11.1) gave, cut down to the fields used. */
class IdSearchTest {
   /** Answers like the TiVo, including its habit of ignoring an episode number that does not exist. */
   static class FakeTivo extends ReplayRemote {
      final List<String> collections = new ArrayList<>(), similar = new ArrayList<>(), onBox = new ArrayList<>(), contents = new ArrayList<>(),
         foreign = new ArrayList<>();
      int contentSearches = 0;

      FakeTivo() throws Exception {
         super(new JSONArray());
      }

      @Override public String bodyId_get() {
         return "tsn:test";
      }

      @Override public JSONObject Command(String type, JSONObject q) {
         try {
            JSONArray out = new JSONArray();
            int offset = q.optInt("offset", 0), count = q.optInt("count", 10);
            boolean bottom = true;
            if (type.equals("collectionSearch")) {
               for (String s : collections)
                  if (new JSONObject(s).getString("title").equalsIgnoreCase(q.getString("title"))
                        && (! q.has("bodyId") || ! s.contains("Canada")))
                     out.put(new JSONObject(s));
            } else if (type.equals("unifiedItemSearch")) {
               assertTrue(q.has("bodyId"));
               if (q.getJSONArray("includeUnifiedItemType").getString(0).equals("collection")) {
                  for (String s : similar)
                     out.put(new JSONObject(s));
               } else {
                  for (String s : contents) {
                     JSONObject j = new JSONObject(s);
                     if (! VideoInfo.normalize(j.optString("subtitle")).equals(VideoInfo.normalize(q.getString("keyword"))))
                        continue;
                     for (String c : collections)
                        if (new JSONObject(c).getString("collectionId").equals(j.getString("collectionId")))
                           j.put("title", new JSONObject(c).getString("title"));
                     for (String c : similar)
                        if (new JSONObject(c).getString("collectionId").equals(j.getString("collectionId")))
                           j.put("title", new JSONObject(c).getString("title"));
                     j.remove("isEpisode");
                     j.put("originalAirdate", "1970-01-01");
                     out.put(j);
                  }
               }
            } else if (type.equals("recordingSearch")) {
               if (onBox.contains(q.getString("collectionId")))
                  out.put(new JSONObject());
            } else if (type.equals("contentSearch")) {
               contentSearches++;
               List<JSONObject> all = new ArrayList<>(), hit = new ArrayList<>();
               for (String s : contents) {
                  JSONObject j = new JSONObject(s);
                  if (q.has("bodyId") && foreign.contains(j.getString("collectionId")))
                     continue;
                  if (q.has("contentId")) {
                     if (q.getJSONArray("contentId").toString().contains("\"" + j.getString("contentId") + "\""))
                        all.add(j);
                     continue;
                  }
                  if (! q.getJSONArray("collectionId").toString().contains("\"" + j.getString("collectionId") + "\""))
                     continue;
                  all.add(j);
                  if (q.has("seasonNumber") && q.has("episodeNum") && j.optInt("seasonNumber", -1) == q.getInt("seasonNumber")
                        && j.getJSONArray("episodeNum").getInt(0) == q.getInt("episodeNum"))
                     hit.add(j);
               }
               if (q.has("seasonNumber") && ! q.has("episodeNum"))
                  all.removeIf(j -> j.optInt("seasonNumber", -1) != q.optInt("seasonNumber", -2));
               List<JSONObject> r = hit.isEmpty() ? all : hit;
               if (! q.has("seasonNumber"))
                  offset = 0;
               for (int i=offset; i<r.size() && i<offset+count; ++i)
                  out.put(r.get(i));
               bottom = offset + count >= r.size();
            }
            JSONObject reply = new JSONObject();
            if (out.length() > 0)
               reply.put(type.equals("unifiedItemSearch") ? "unifiedItem" : type.replace("Search", ""), out);
            reply.put("isBottom", bottom);
            return reply;
         } catch (Exception e) {
            throw new RuntimeException(e);
         }
      }

      void collection(String id, String type, String title, int year) {
         collections.add(collectionJson(id, type, title, year));
      }

      static String collectionJson(String id, String type, String title, int year) {
         return "{type:collection,collectionId:\"" + id + "\",collectionType:" + type + ",title:\"" + title + "\""
            + (year > 0 ? ",movieYear:" + year : "") + "}";
      }

      void episode(String cl, String ct, int s, int e, String title, String date) {
         contents.add("{type:content,collectionId:\"" + cl + "\",contentId:\"" + ct + "\",isEpisode:true,seasonNumber:" + s
            + ",episodeNum:[" + e + "],subtitle:\"" + title + "\",originalAirdate:\"" + date + "\",title:x}");
      }
   }

   private static FakeTivo fatherBrown() throws Exception {
      FakeTivo t = new FakeTivo();
      t.collection("tivo:cl.291315", "series", "Father Brown", 0);
      t.collection("tivo:cl.345657340", "movie", "Father Brown", 1954);
      t.collection("tivo:cl.265039095", "series", "Father Brown", 0);
      t.episode("tivo:cl.291315", "tivo:ct.11", 1, 1, "The Hammer of God", "1974-09-26");
      t.contents.add("{type:content,collectionId:\"tivo:cl.265039095\",contentId:\"tivo:ct.265037164\",isEpisode:false,title:x}");
      t.episode("tivo:cl.265039095", "tivo:ct.111", 1, 1, "The Hammer of God", "2013-01-14");
      t.episode("tivo:cl.265039095", "tivo:ct.422721386", 8, 9, "The Fall of the House of St Gardner", "2020-01-16");
      return t;
   }

   private static IdSearch.Result lookup(FakeTivo t, String file) throws Exception {
      return new IdSearch(t, () -> false).lookup(VideoInfo.fromName(file));
   }

   // File names have no colons, and only the keyword search finds the movie without it
   @Test void aMovieIsFoundWithoutTheColonOfItsTitle() throws Exception {
      FakeTivo t = new FakeTivo();
      t.similar.add("{type:content,collectionId:\"tivo:cl.548664372\",contentId:\"tivo:ct.550944752\",collectionType:series,movieYear:2026,"
         + "title:\"Star Wars The Last Jedi\"}");
      t.similar.add("{type:content,collectionId:\"tivo:cl.356227505\",contentId:\"tivo:ct.357024542\",movieYear:2017,"
         + "title:\"Star Wars: The Last Jedi\"}");
      t.contents.add("{type:content,collectionId:\"tivo:cl.356227505\",contentId:\"tivo:ct.357024542\",movieYear:2017,"
         + "title:\"Star Wars: The Last Jedi\"}");
      IdSearch.Result r = lookup(t, "Star Wars The Last Jedi (2017).mkv");
      assertEquals(1, r.titles.size(), "not the episode of a series");
      assertTrue(r.titles.get(0).movie);
      assertEquals("MV0356227505-0357024542", r.clear.programId);
   }

   @Test void picksTheSeriesThatHasTheEpisode() throws Exception {
      VideoInfo v = VideoInfo.fromName("Father Brown - s08e09 - The Fall of the House of St Gardner 2020-01-16.mp4");
      IdSearch.Result r = new IdSearch(fatherBrown(), () -> false).lookup(v);
      assertNotNull(r.clear);
      r.clear.applyTo(v);
      assertEquals("SH0265039095", v.seriesId);
      assertEquals("EP0265039095-0422721386", v.programId);
      assertTrue(v.hasIds());
   }

   @Test void sameEpisodeInTwoSeriesIsDecidedByTheDateOrLeftToTheUser() throws Exception {
      IdSearch.Result r = lookup(fatherBrown(), "Father Brown - s01e01 - The Hammer of God 2013-01-14.mp4");
      assertEquals("tivo:ct.111", r.clear.contentId);
      r = lookup(fatherBrown(), "Father Brown - s01e01 - The Hammer of God.mp4");
      assertNull(r.clear);
      assertEquals(2, r.programs.size());
   }

   @Test void renumberedEpisodeIsFoundByItsTitle() throws Exception {
      FakeTivo t = fatherBrown();
      t.collection("tivo:cl.555444269", "series", "Father Brown", 0);
      t.contents.add("{type:content,collectionId:\"tivo:cl.555444269\",contentId:\"tivo:ct.555444272\",isEpisode:true,"
         + "subtitle:\"The Children of Kalon\",title:x}");
      t.episode("tivo:cl.265039095", "tivo:ct.1", 8, 15, "Another One", "2021-01-01");
      t.episode("tivo:cl.265039095", "tivo:ct.452829007", 9, 4, "The Children of Kalon", "2022-04-16");
      IdSearch.Result r = lookup(t, "Father Brown - s08e15 - The Children of Kalon 2022-01-01.mp4");
      assertEquals("tivo:ct.452829007", r.clear.contentId);
   }

   @Test void showWithoutEpisodeDataOffersTheSeriesEntry() throws Exception {
      IdSearch.Result r = lookup(fatherBrown(), "Father Brown - 2023-07-31.mp4");
      assertNull(r.clear);
      assertEquals("SH0265039095-0265037164", r.programs.get(0).programId);
   }

   @Test void findsAnEpisodeByItsTitleAlone() throws Exception {
      IdSearch.Result r = lookup(fatherBrown(), "Father Brown -- The Fall of the House of St. Gardner 2021-05-05.mp4");
      assertEquals("tivo:ct.422721386", r.clear.contentId);
   }

   @Test void anEpisodeNumberThatDoesNotExistMatchesNothing() throws Exception {
      IdSearch.Result r = lookup(fatherBrown(), "Father.Brown.S88E09.1080p.mkv");
      assertNull(r.clear);
      assertTrue(r.programs.isEmpty());
      assertEquals(3, r.titles.size());
   }

   @Test void aNumberWhoseTitleDisagreesIsNotClear() throws Exception {
      IdSearch.Result r = lookup(fatherBrown(), "Father Brown - s08e09 - Something Else.mp4");
      assertNull(r.clear);
   }

   @Test void titleWithoutItsApostropheIsFoundAndStreamingOffersAreSkipped() throws Exception {
      FakeTivo t = new FakeTivo();
      t.similar.add(FakeTivo.collectionJson("tivo:cl.ts.7908169", "special", "America's Test Kitchen", 0));
      t.similar.add(FakeTivo.collectionJson("tivo:cl.518235703", "series", "America's Test Kitchen: The Next Generation", 0));
      t.similar.add(FakeTivo.collectionJson("tivo:cl.10327616", "series", "America's Test Kitchen", 0));
      t.episode("tivo:cl.10327616", "tivo:ct.5", 23, 1, "Tasty Thai", "2020-05-02");
      IdSearch.Result r = lookup(t, "Americas Test Kitchen -- Tasty Thai 2020-05-02.mp4");
      assertEquals("EP0010327616-0000000005", r.clear.programId);
      assertEquals(2, r.titles.size());
      assertEquals("America's Test Kitchen", r.titles.get(0).title);
   }

   @Test void movieGoesByItsYear() throws Exception {
      FakeTivo t = new FakeTivo();
      t.collection("tivo:cl.7", "movie", "Dune", 1984);
      t.collection("tivo:cl.8", "movie", "Dune", 2021);
      for (String n : new String[] {"7", "8"})
         t.contents.add("{type:content,collectionId:\"tivo:cl." + n + "\",contentId:\"tivo:ct.9" + n + "\",isEpisode:true,movieYear:"
            + (n.equals("7") ? 1984 : 2021) + "}");
      VideoInfo v = VideoInfo.fromName("Dune (2021).mkv");
      new IdSearch(t, () -> false).lookup(v).clear.applyTo(v);
      assertEquals("MV0000000008", v.seriesId);
      assertEquals("MV0000000008-0000000098", v.programId);
      assertTrue(v.movie);
      assertNull(lookup(t, "Dune.mkv").clear);
   }

   @Test void renamedSeriesGoesByWhatTheTivoAlreadyHas() throws Exception {
      FakeTivo t = new FakeTivo();
      t.collection("tivo:cl.439519406", "series", "Miss Scarlet and the Duke on Masterpiece", 0);
      t.collection("tivo:cl.433932617", "series", "Miss Scarlet on Masterpiece", 0);
      t.collection("tivo:cl.99", "series", "Night Court", 0);
      t.episode("tivo:cl.439519406", "tivo:ct.1", 2, 5, "Quarter to Midnight", "2022-11-13");
      t.episode("tivo:cl.433932617", "tivo:ct.2", 2, 5, "Quarter to Midnight", "2022-11-13");
      t.episode("tivo:cl.99", "tivo:ct.3", 2, 5, "Quarter to Midnight", "2022-11-13");
      String file = "Miss Scarlet and the Duke on Masterpiece - s02e05 - Quarter to Midnight 2022-11-13.mp4";
      IdSearch.Result r = lookup(t, file);
      assertEquals(2, r.programs.size());
      assertEquals("tivo:ct.1", r.clear.contentId, "the exact title, if the TiVo has neither");
      t.onBox.add("tivo:cl.433932617");
      assertEquals("tivo:ct.2", lookup(t, file).clear.contentId);
   }

   @Test void foreignCopyThatIsOnlySimilarLosesTheTie() throws Exception {
      FakeTivo t = new FakeTivo();
      t.collection("tivo:cl.49575179", "series", "The Closer", 0);
      t.similar.add(FakeTivo.collectionJson("tivo:cl.77", "series", "The Closer", 0));
      t.contents.add("{type:content,collectionId:\"tivo:cl.77\",contentId:\"tivo:ct.2\",isEpisode:true,seasonNumber:2,episodeNum:[6],"
         + "subtitle:\"Out of Focus\",originalAirdate:\"2006-07-17\",title:\"The Closer\"}");
      t.episode("tivo:cl.49575179", "tivo:ct.1", 2, 6, "Out of Focus", "2006-07-17");
      IdSearch.Result r = lookup(t, "The Closer - s02e06 - Out of Focus 2006-07-17.mkv");
      assertEquals(2, r.programs.size());
      assertEquals("tivo:ct.1", r.clear.contentId);
   }

   @Test void searchesWiderForAShowOutsideTheRegion() throws Exception {
      FakeTivo t = new FakeTivo();
      t.collection("tivo:cl.5", "series", "Canada Bakes", 0);
      t.episode("tivo:cl.5", "tivo:ct.6", 4, 2, "Think Outside the Bar", "2023-08-12");
      assertEquals("EP0000000005-0000000006", lookup(t, "Canada Bakes - s04e02 - Other 2023-08-12.mp4").programs.get(0).programId);
   }

   @Test void listsTheEpisodesOfAShowOutsideTheRegion() throws Exception {
      FakeTivo t = new FakeTivo();
      t.collection("tivo:cl.5", "series", "Canada Bakes", 0);
      t.foreign.add("tivo:cl.5");
      t.episode("tivo:cl.5", "tivo:ct.6", 4, 2, "Think Outside the Bar", "2023-08-12");
      IdSearch.Result r = lookup(t, "Canada Bakes - s09e09.mp4");
      assertTrue(r.programs.isEmpty());
      // The dialog makes a new search for each question
      assertEquals(1, new IdSearch(t, () -> false).programs(r.titles.get(0), 4).size());
      assertEquals(1, new IdSearch(t, () -> false).programs(r.titles.get(0), -1).size());
      assertTrue(new IdSearch(t, () -> false).programs(r.titles.get(0), 3).isEmpty());
   }

   @Test void readsEveryPageOfASeason() throws Exception {
      FakeTivo t = new FakeTivo();
      for (int i=1; i<=120; ++i)
         t.episode("tivo:cl.7", "tivo:ct." + (1000 + i), 1, i, "Part " + i, "2020-01-01");
      t.episode("tivo:cl.7", "tivo:ct.5", 2, 1, "Later", "2021-01-01");
      IdSearch.Title title = new IdSearch.Title();
      title.collectionId = "tivo:cl.7";
      List<IdSearch.Program> list = new IdSearch(t, () -> false).findSeason(title, 1);
      assertEquals(120, list.size());
      assertEquals("tivo:ct.1120", list.get(119).contentId);
      assertEquals(3, t.contentSearches);
   }
}
