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

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What is in a video file and what has to be done to it. The TiVo never
 * checks: it copies anything and then plays it black or silent, so this
 * decides from what "ffmpeg -i" prints. Tested on a Bolt and a Mini.
 */
public class MediaPlan {
   private static final Pattern STREAM = Pattern.compile("^\\s*Stream #0:(\\d+)\\S*: (Video|Audio): (\\w+)(.*)$");
   private static final Pattern SIZE = Pattern.compile("[ ,](\\d{2,5})x(\\d{2,5})(?=[ ,]|$)");
   private static final Pattern RATE = Pattern.compile(", (\\d+) kb/s");
   private static final Pattern TOTAL_RATE = Pattern.compile("bitrate: (\\d+) kb/s");
   private static final Pattern FPS = Pattern.compile(", (\\d+(?:\\.\\d+)?) (?:fps|tbr)");
   private static final Pattern ROTATION = Pattern.compile("(?i)^\\s*display ?matrix: rotation of (-?\\d+(?:\\.\\d+)?) degrees");
   private static final int AUDIO_RATE = 448;
   private static final double MAX_FPS = 61;   // a TiVo does 60, with some room for odd numbers
   // kbit/s of the whole file. A Mini gets no more than about 35000 from a Bolt: 30000 was smooth, 35000 stuttered after 15 s.
   static final int MINI_RATE = 30000;
   private static final Pattern DURATION = Pattern.compile("^\\s*Duration: (\\d+):(\\d+):(\\d+(?:\\.\\d+)?)");
   private static final List<String> AUDIO = Arrays.asList("ac3", "aac", "aac_latm", "mp2", "mp3");

   public double duration = 0;
   public int width = 0, height = 0;
   public String videoCodec = null;
   private int videoStream = -1;
   private boolean plain420 = false;
   private boolean deep420 = false;    // the same with 10 bits
   private boolean rotated = false;    // stands on its side in the file, which a transport stream cannot say
   private int totalRate = 0;          // kbit/s of the whole file, 0 if unknown
   private double fps = 0;
   private final List<Integer> audioRates = new ArrayList<Integer>();
   private final List<Integer> audioStreams = new ArrayList<Integer>();
   private final List<String> audioCodecs = new ArrayList<String>();
   private final Map<String,Double> timeBases = new HashMap<String,Double>();

   /** @param lines what ffmpeg -i printed */
   public static MediaPlan parse(List<String> lines) {
      MediaPlan p = new MediaPlan();
      int current = -1;   // the stream that the lines are about
      for (String line : lines) {
         Matcher m = DURATION.matcher(line);
         if (m.find())
            p.duration = Integer.parseInt(m.group(1)) * 3600 + Integer.parseInt(m.group(2)) * 60 + Double.parseDouble(m.group(3));
         m = TOTAL_RATE.matcher(line);
         if (m.find())
            p.totalRate = Integer.parseInt(m.group(1));
         m = ROTATION.matcher(line);
         if (m.find() && current >= 0 && current == p.videoStream)
            p.rotated = Math.abs(Double.parseDouble(m.group(1))) >= 1;
         m = STREAM.matcher(line);
         if (! m.matches()) {
            if (line.contains("Stream #"))
               current = -1;
            continue;
         }
         int stream = Integer.parseInt(m.group(1));
         current = stream;
         String codec = m.group(3), rest = m.group(4);
         if (m.group(2).equals("Audio")) {
            p.audioStreams.add(stream);
            p.audioCodecs.add(codec);
            Matcher rate = RATE.matcher(rest);
            p.audioRates.add(rate.find() ? Integer.parseInt(rate.group(1)) : 640);
         } else if (p.videoStream < 0 && ! rest.contains("(attached pic)")) {
            Matcher size = SIZE.matcher(rest);
            if (! size.find())
               continue;
            p.videoStream = stream;
            p.videoCodec = codec;
            p.width = Integer.parseInt(size.group(1));
            p.height = Integer.parseInt(size.group(2));
            Matcher f = FPS.matcher(rest);
            p.fps = f.find() ? Double.parseDouble(f.group(1)) : 0;
            p.plain420 = rest.matches(".*[ ,]yuvj?420p(?:[ ,(].*|$)");
            p.deep420 = rest.matches(".*[ ,]yuv420p10[lb]e(?:[ ,(].*|$)");
         }
      }
      return p;
   }

   public boolean hasVideo() {
      return videoStream >= 0;
   }

   public boolean isHevc() {
      return "hevc".equals(videoCodec);
   }

   /** Whether it would stutter on a Mini. The TiVo itself was smooth up to 40000. */
   public boolean isTooFastForMini() {
      return totalRate > MINI_RATE;
   }

   /** @param keepHevc true if it is only watched on the TiVo itself: a Mini shows HEVC as black, and stutters at a high bitrate */
   public boolean copiesVideo(boolean keepHevc) {
      if (! keepHevc && isTooFastForMini())
         return false;
      if (rotated || fps > MAX_FPS)
         return false;
      if (isHevc())
         return keepHevc && (plain420 || deep420);
      return ("h264".equals(videoCodec) || "mpeg2video".equals(videoCodec)) && plain420 && width <= 1920 && height <= 1088;
   }

   public boolean copiesAudio() {
      return AUDIO.containsAll(audioCodecs);
   }

   /**
    * The encoder that is really used: one for HEVC only if that can be watched.
    * @param wanted what the user chose
    */
   static Encoder encoder(boolean keepHevc, Encoder wanted) {
      return keepHevc ? wanted : wanted.h264();
   }

   /**
    * The most kbit/s for converted video: enough for its size and quality, but
    * no more than the original can need. A better quality needs a higher limit
    * to show, and HEVC gets by with less.
    */
   int videoRate(boolean keepHevc, Encoder wanted, int quality) {
      Encoder e = encoder(keepHevc, wanted);
      double rate = height >= 1000 || width >= 1900 ? 8000 : height >= 700 ? 5000 : 3000;
      if (e.hevc && (width > 1920 || height > 1088))
         rate = 24000;
      if (fps > 31)
         rate = rate * 5 / 4;
      if (totalRate > 0)
         rate = Math.max(2000, Math.min(rate, totalRate * 2.5));
      if (e.hevc)
         rate = rate * 3 / 4;
      return (int)Math.max(500, Math.min(40000, rate * Math.pow(2, (Encoder.DEFAULT_QUALITY - quality) / 6.0)));
   }

   /**
    * The most bytes that can come out if the video is converted, 0 if it is
    * copied. The TiVo must know the size before ffmpeg is done, so the rate is
    * capped and this is what it can reach. {@link #duration} has to be right.
    */
   public long sizeLimit(boolean keepHevc, Encoder wanted, int quality) {
      if (copiesVideo(keepHevc))
         return 0;
      double audio = 0;
      for (int i = 0; i < audioCodecs.size(); ++i)
         audio += (AUDIO.contains(audioCodecs.get(i)) ? audioRates.get(i) : AUDIO_RATE) * 1.12;
      return limit(videoRate(keepHevc, wanted, quality), audio, duration);
   }

   // With room for the transport stream, which takes 8 percent in the ffmpeg that comes with kmttg, and for the two seconds that an encoder can be ahead of the rate
   static long limit(int videoRate, double audioRate, double seconds) {
      return (long)((seconds + 2) * (videoRate * 1.10 + 100 + audioRate) * 125 + videoRate * 2 * 125 + 1000000);
   }

   private List<String> input(String ffmpeg, File in) {
      List<String> c = new ArrayList<String>(Arrays.asList(ffmpeg, "-hide_banner", "-v", "error", "-nostdin", "-nostats",
         "-progress", "pipe:2", "-fflags", "+genpts", "-i", in.getPath(), "-map", "0:" + videoStream));
      for (int s : audioStreams)
         c.addAll(Arrays.asList("-map", "0:" + s));
      return c;
   }

   /**
    * Lists all packets, for {@link #addPacket}. What ffmpeg -i gives as the
    * duration can be missing, a guess, or what a damaged file was meant to have.
    */
   public List<String> packetCommand(String ffmpeg, File in) {
      List<String> c = input(ffmpeg, in);
      c.addAll(Arrays.asList("-c", "copy", "-f", "framecrc", "pipe:1"));
      return c;
   }

   /**
    * Takes a line that {@link #packetCommand} printed.
    * @return when that packet ends in seconds, 0 if it does not say
    */
   public double addPacket(String line) {
      try {
         if (line.startsWith("#tb ")) {
            // #tb 0: 1/90000
            String[] f = line.substring(4).split("[: /]+");
            timeBases.put(f[0], Double.parseDouble(f[1]) / Double.parseDouble(f[2]));
         } else if (! line.startsWith("#")) {
            // stream, dts, pts, duration, size, checksum
            String[] f = line.trim().split(",\\s*", 5);
            if (f.length == 5 && timeBases.containsKey(f[0]))
               return Math.max(0, (Math.max(Long.parseLong(f[1]), Long.parseLong(f[2])) + (double)Long.parseLong(f[3])) * timeBases.get(f[0]));
         }
      } catch (RuntimeException e) {
         // Something else
      }
      return 0;
   }

   /** The real duration, and the bitrate that follows from it. */
   public void setDuration(double seconds, long fileSize) {
      duration = seconds;
      totalRate = (int)Math.min(Integer.MAX_VALUE, fileSize / 125 / Math.max(1, seconds));
   }

   /** ffmpeg from this file to a transport stream on stdout. Only video and audio go along: the TiVo stumbles over the private stream in recordings of its own. */
   public List<String> command(String ffmpeg, File in, boolean keepHevc, Encoder wanted, int quality) {
      List<String> c = input(ffmpeg, in);
      if (copiesVideo(keepHevc)) {
         // The rate drops and changes nothing in a copy. It makes an old ffmpeg write a clock (PCR) every 2 pictures instead of only
         // at keyframes. A TiVo takes more than 1 s without one for a break: it then lists the video too long, and resumes too early.
         c.addAll(Arrays.asList("-c:v", "copy", "-r", "20"));
      } else {
         Encoder e = encoder(keepHevc, wanted);
         c.addAll(e.options(quality, videoRate(keepHevc, wanted, quality), Math.min(fps, 60)));
         // Never larger. The ffmpeg that comes with kmttg lacks scale's force_divisible_by.
         String shrink = e.hevc ? "min(1\\,min(3840/iw\\,2160/ih))" : "min(1\\,min(1920/iw\\,1080/ih))";
         // 119.88 becomes 59.94
         String slow = fps <= MAX_FPS ? "" : Math.abs(fps - Math.rint(fps)) > 0.01 ? "fps=60000/1001," : "fps=60,";
         // Only touches frames that are marked as interlaced: the new video is progressive, so the lines would stay visible
         c.addAll(Arrays.asList("-vf", "yadif=0:-1:1," + slow + "scale=trunc(iw*" + shrink + "/2)*2:trunc(ih*" + shrink + "/2)*2"));
      }
      for (int i = 0; i < audioCodecs.size(); ++i) {
         c.addAll(Arrays.asList("-c:a:" + i, AUDIO.contains(audioCodecs.get(i)) ? "copy" : "ac3"));
         if (! AUDIO.contains(audioCodecs.get(i)))
            // AC-3 has no 96 kHz, and the ffmpeg that comes with kmttg does not change that by itself
            c.addAll(Arrays.asList("-b:a:" + i, AUDIO_RATE + "k", "-ar:a:" + i, "48000"));
      }
      c.addAll(Arrays.asList("-f", "mpegts", "pipe:1"));
      return c;
   }
}
