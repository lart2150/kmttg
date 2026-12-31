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
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.tivo.kmttg.util.debug;

/**
 * Finds out which encoders work here. That an ffmpeg lists one only says that
 * it was built in, so each has to make a short video, with the options of the
 * real thing. It is noise that takes many times the allowed bitrate, so one that
 * ignores the limit is not offered either. Only libx264 is taken for granted.
 */
public class EncoderCheck {
   private static final int RATE = 1000, SECONDS = 4, TIMEOUT = 20;
   private static final String NOISE = "color=c=gray:s=640x360:r=30,noise=alls=40:allf=t+u";
   private static final Map<String,List<Encoder>> known = new HashMap<String,List<Encoder>>();

   /** Runs a command. Replaced in the tests. */
   interface Runner {
      /**
       * @param text gets the lines that it prints, if not null
       * @return the number of bytes it wrote to stdout, or -1 if it failed or took too long
       */
      long run(List<String> command, List<String> text);
   }

   /** Takes some seconds the first time. Software H.264 is always in it. */
   public static synchronized List<Encoder> available(String ffmpeg) {
      File f = new File(ffmpeg == null ? "" : ffmpeg);
      if (! f.isFile())
         return Arrays.asList(Encoder.X264);
      String key = f.getAbsolutePath() + "|" + f.lastModified();
      List<Encoder> found = known.get(key);
      if (found == null) {
         found = check(ffmpeg, EncoderCheck::run);
         known.put(key, found);
      }
      return new ArrayList<Encoder>(found);
   }

   static List<Encoder> check(String ffmpeg, Runner runner) {
      List<String> lines = new ArrayList<String>();
      runner.run(Arrays.asList(ffmpeg, "-hide_banner", "-v", "error", "-encoders"), lines);
      List<Encoder> found = new ArrayList<Encoder>();
      for (Encoder e : Encoder.values()) {
         boolean listed = false;
         for (String line : lines)
            listed |= line.matches("\\s*V\\S*\\s+" + e.ffmpegName + "\\s.*");
         if (e == Encoder.X264 || listed && works(e, runner.run(testCommand(ffmpeg, e), null)))
            found.add(e);
      }
      return found;
   }

   /** Like "8.1-full_build (2026)", or null if it does not run. */
   public static String version(String ffmpeg) {
      List<String> lines = new ArrayList<String>();
      if (ffmpeg == null || ! new File(ffmpeg).isFile() || run(Arrays.asList(ffmpeg, "-version"), lines) < 0 || lines.isEmpty())
         return null;
      return parseVersion(lines.get(0));
   }

   static String parseVersion(String line) {
      Matcher m = Pattern.compile("ffmpeg version (\\S+)(?:.*-(\\d{4}) the FFmpeg)?.*").matcher(line);
      return ! m.matches() ? line : m.group(1) + (m.group(2) == null ? "" : " (" + m.group(2) + ")");
   }

   private static boolean works(Encoder e, long bytes) {
      boolean ok = bytes > 0 && bytes <= testLimit();
      debug.print(e + ": " + bytes + " bytes, " + (ok ? "works" : "not usable"));
      return ok;
   }

   static long testLimit() {
      return MediaPlan.limit(RATE, 0, SECONDS);
   }

   static List<String> testCommand(String ffmpeg, Encoder e) {
      List<String> c = new ArrayList<String>(Arrays.asList(ffmpeg, "-hide_banner", "-v", "error", "-nostdin",
         "-f", "lavfi", "-i", NOISE, "-t", "" + SECONDS));
      c.addAll(e.options(Encoder.DEFAULT_QUALITY, RATE, 30));
      c.addAll(Arrays.asList("-f", "mpegts", "pipe:1"));
      return c;
   }

   private static long run(List<String> command, List<String> text) {
      Process p;
      try {
         p = new ProcessBuilder(command).redirectError(new File(System.getProperty("os.name").startsWith("Windows") ? "NUL" : "/dev/null")).start();
      } catch (IOException e) {
         debug.print("" + e);
         return -1;
      }
      long[] bytes = new long[1];
      Thread reader = new Thread(() -> {
         try (InputStream in = p.getInputStream()) {
            if (text != null) {
               BufferedReader r = new BufferedReader(new InputStreamReader(in));
               for (String line; (line = r.readLine()) != null; )
                  text.add(line);
            } else {
               byte[] b = new byte[1 << 16];
               for (int n; (n = in.read(b)) >= 0; )
                  bytes[0] += n;
            }
         } catch (IOException e) {
            // Stopped
         }
      }, "encoder check");
      reader.setDaemon(true);
      reader.start();
      try {
         p.getOutputStream().close();
         if (! p.waitFor(TIMEOUT, TimeUnit.SECONDS))
            return -1;
         reader.join(5000);
         return p.exitValue() == 0 && ! reader.isAlive() ? bytes[0] : -1;
      } catch (IOException e) {
         return -1;
      } catch (InterruptedException e) {
         Thread.currentThread().interrupt();
         return -1;
      } finally {
         p.destroyForcibly();
      }
   }
}
