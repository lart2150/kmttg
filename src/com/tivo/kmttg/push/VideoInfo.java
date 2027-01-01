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

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.Serializable;
import java.io.StringReader;
import java.io.Writer;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.text.Normalizer;
import java.time.LocalDate;
import java.time.Year;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What is known about a video file that is going to be pushed to a TiVo: the
 * show it holds and, once found, the TiVo ids that file it under that show.
 * Starts from the file name and the pyTivo metadata file beside it, if any.
 */
public class VideoInfo implements Serializable, Cloneable {
   private static final long serialVersionUID = 1L;
   private static final Pattern DATE = Pattern.compile("[\\s-]+(\\d{4}-\\d{2}-\\d{2})$");
   private static final Pattern EPISODE = Pattern.compile("(?i)^(.+?)[ .]+(?:- )?s(\\d{1,9})[ .]?e(\\d{1,9})(?:(?: - |[ .]+)(.+))?$");
   // The last year, as a title can have one too: "Wonder Woman 1984 (2020)"
   private static final Pattern YEAR = Pattern.compile("^(.+)[ (\\[]+((?:19|20)\\d\\d)(?:[)\\] ].*)?$");
   private static final Pattern SEASON_EPISODE = Pattern.compile("s(\\d{1,9})e(\\d{1,9})");
   private static final Pattern SERIES_ID = Pattern.compile("(?:SH|MV)\\d{10}");
   private static final Pattern PROGRAM_ID = Pattern.compile("(?:EP|SH|MV)\\d{10}-\\d{10}");

   public String title = "";
   public String episodeTitle = "";
   public String description = "";
   public int season = -1;
   public int episode = -1;
   /** Original air date as yyyy-mm-dd, or empty. */
   public String airDate = "";
   /** Year of a movie, or 0. */
   public int year = 0;
   public boolean movie = false;
   public String callsign = "";
   public String channel = "";
   /** TiVo ids such as SH0265039095 and EP0265039095-0422721386, or empty. */
   public String seriesId = "";
   public String programId = "";
   /** The metadata file this was read from, or null. */
   public File metaFile = null;

   /** A copy under another title. */
   public VideoInfo withTitle(String title) {
      try {
         VideoInfo v = (VideoInfo)clone();
         v.title = title;
         return v;
      } catch (CloneNotSupportedException e) {
         throw new IllegalStateException(e);
      }
   }

   public boolean hasIds() {
      return validIds(seriesId, programId);
   }

   public boolean hasEpisodeNumber() {
      return season >= 0 && episode >= 0;
   }

   /** True if both ids are well formed and belong together. */
   public static boolean validIds(String seriesId, String programId) {
      return SERIES_ID.matcher(seriesId).matches() && PROGRAM_ID.matcher(programId).matches()
         && seriesId.substring(2).equals(programId.substring(2, 12))
         && seriesId.startsWith("MV") == programId.startsWith("MV");
   }

   /** Everything the file name and its metadata file say. */
   public static VideoInfo forFile(File video) {
      VideoInfo info = fromName(video.getName());
      File meta = findMetaFile(video);
      if (meta != null) {
         try {
            info.apply(readMeta(meta));
            info.metaFile = meta;
         } catch (IOException e) {
            // Unreadable: carry on with what the name says
         }
      }
      return info;
   }

   /**
    * Parse kmttg's own naming, "Title - s01e02 - Episode 2024-01-31" or
    * "Title -- Episode 2024-01-31", plus the usual movie forms "Title (1998)"
    * and "Title.1998.1080p.WEB-DL".
    */
   public static VideoInfo fromName(String fileName) {
      VideoInfo info = new VideoInfo();
      String stem = fileName.replaceFirst("\\.[^.\\s]{1,5}$", "").replaceFirst("_cut$", "").trim();
      Matcher m = DATE.matcher(stem);
      if (m.find() && isDate(m.group(1))) {
         info.airDate = m.group(1);
         stem = stem.substring(0, m.start());
      }
      m = EPISODE.matcher(stem);
      if (m.matches()) {
         info.title = undot(m.group(1));
         info.season = Integer.parseInt(m.group(2));
         info.episode = Integer.parseInt(m.group(3));
         // After a scene style name the rest is codec and source, not a title
         if (m.group(4) != null && stem.contains(" "))
            info.episodeTitle = m.group(4).trim();
      } else if (stem.contains(" -- ")) {
         int i = stem.indexOf(" -- ");
         info.title = stem.substring(0, i).trim();
         info.episodeTitle = stem.substring(i + 4).trim();
      } else {
         stem = undot(stem);
         m = YEAR.matcher(stem);
         if (m.matches() && Integer.parseInt(m.group(2)) <= Year.now().getValue() + 1) {
            info.year = Integer.parseInt(m.group(2));
            stem = m.group(1);
         }
         info.title = stem.trim();
         info.movie = info.airDate.isEmpty();
      }
      return info;
   }

   private static String undot(String s) {
      return (s.contains(" ") ? s : s.replaceAll("\\.(?!\\.)", " ")).trim();
   }

   private static boolean isDate(String s) {
      try {
         LocalDate.parse(s);
         return true;
      } catch (DateTimeParseException e) {
         return false;
      }
   }

   /**
    * The metadata file that goes with a video: its own name plus .txt, or one
    * of the names left behind by earlier steps of the kmttg job.
    */
   public static File findMetaFile(File video) {
      String path = video.getPath();
      String stem = path.replaceFirst("\\.[^.\\\\/]+$", "");
      String[] names = {
         path + ".txt", stem + "_cut.mpg.txt", stem + "_cut.ts.txt", stem + ".mpg.txt", stem + ".ts.txt",
         stem + ".mp4.txt", stem + ".TiVo.txt"
      };
      for (String name : names) {
         File f = new File(name);
         if (f.isFile())
            return f;
      }
      return null;
   }

   // createMeta writes in the PC's own character set, which was not UTF-8 on Windows before Java 18
   private static String readText(File f) throws IOException {
      byte[] b = Files.readAllBytes(f.toPath());
      try {
         return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(b)).toString();
      } catch (CharacterCodingException e) {
         return new String(b, Charset.forName("windows-1252"));
      }
   }

   /** First value of every key. */
   static Map<String,String> readMeta(File f) throws IOException {
      Map<String,String> data = new HashMap<String,String>();
      try (BufferedReader in = new BufferedReader(new StringReader(readText(f)))) {
         String line;
         while ((line = in.readLine()) != null) {
            int i = line.indexOf(':');
            if (i > 0 && ! line.substring(i + 1).trim().isEmpty())
               data.putIfAbsent(line.substring(0, i).trim(), line.substring(i + 1).trim());
         }
      }
      return data;
   }

   /** Metadata wins over the file name, which has lost its punctuation. */
   void apply(Map<String,String> data) {
      if (data.containsKey("seriesTitle"))
         title = data.get("seriesTitle");
      else if (data.containsKey("title"))
         title = data.get("title");
      episodeTitle = data.getOrDefault("episodeTitle", episodeTitle);
      description = data.getOrDefault("description", description);
      callsign = data.getOrDefault("callsign", callsign);
      channel = data.getOrDefault("displayMajorNumber", channel);
      String s = data.getOrDefault("originalAirDate", "");
      if (s.length() >= 10 && isDate(s.substring(0, 10)))
         airDate = s.substring(0, 10);
      s = data.getOrDefault("movieYear", "");
      if (s.matches("\\d{4}"))
         year = Integer.parseInt(s);
      if (s.length() > 0)
         movie = true;
      if (data.containsKey("episodeTitle") || "true".equalsIgnoreCase(data.get("isEpisode"))
            || "true".equalsIgnoreCase(data.get("isEpisodic")))
         movie = false;
      // 809 is season 8 episode 9. Only used when the name did not say.
      s = data.getOrDefault("episodeNumber", "");
      if (! hasEpisodeNumber() && s.matches("\\d{3,6}")) {
         season = Integer.parseInt(s.substring(0, s.length() - 2));
         episode = Integer.parseInt(s.substring(s.length() - 2));
      }
      // Ours, from the user's choice, so it is right even where the name has an older number
      Matcher m = SEASON_EPISODE.matcher(data.getOrDefault("seasonEpisode", ""));
      if (m.matches()) {
         season = Integer.parseInt(m.group(1));
         episode = Integer.parseInt(m.group(2));
      }
      String series = data.getOrDefault("seriesId", ""), program = data.getOrDefault("programId", "");
      if (validIds(series, program)) {
         seriesId = series;
         programId = program;
         movie = program.startsWith("MV");
      }
   }

   /**
    * Write a new pyTivo metadata file, so the next push needs no search.
    * Fails if the file is already there.
    */
   public void writeMeta(File f) throws IOException {
      StringBuilder b = new StringBuilder();
      line(b, "title", title);
      if (! movie)
         line(b, "seriesTitle", title);
      line(b, "description", description);
      if (movie && year > 0)
         line(b, "movieYear", "" + year);
      line(b, "isEpisode", movie ? "false" : "true");
      if (! airDate.isEmpty())
         line(b, "originalAirDate", airDate + "T00:00:00Z");
      line(b, "episodeTitle", episodeTitle);
      line(b, "isEpisodic", movie ? "false" : "true");
      if (hasEpisodeNumber()) {
         line(b, "episodeNumber", String.format("%d%02d", season, episode));
         line(b, "seasonEpisode", String.format("s%02de%02d", season, episode));
      }
      line(b, "displayMajorNumber", channel);
      line(b, "callsign", callsign);
      line(b, "seriesId", seriesId);
      line(b, "programId", programId);
      try (Writer w = Files.newBufferedWriter(f.toPath(), StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW)) {
         w.write(b.toString());
      }
   }

   private static void line(StringBuilder b, String key, String value) {
      if (! value.isEmpty())
         b.append(key).append(" : ").append(value.replaceAll("[\\r\\n]+", " ")).append("\r\n");
   }

   /** Lower case letters and digits only, so "Cant" equals "Can't" and "Crepe" equals "Crêpe". */
   public static String normalize(String s) {
      return Normalizer.normalize(s, Normalizer.Form.NFD).toLowerCase(Locale.ROOT)
         .replace("&", "and").replaceAll("[^\\p{L}\\p{Nd}]", "");
   }
}
