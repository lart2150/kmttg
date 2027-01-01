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

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.List;

/**
 * The part of an H.264 video that says what a decoder needs (the sequence
 * parameter set). "ffmpeg -i" does not show these, and a TiVo can stay black
 * because of them.
 */
class H264Header {
   private static final int MOST = 4 << 20;   // it comes before the first picture

   final int level;                  // 41 is 4.1
   final boolean constraintSet5;
   final int referenceFrames;
   final int macroblocks;            // in a frame

   private final byte[] data;
   private int bit = 0;

   /** @param sps without its first byte, which only says what it is */
   private H264Header(byte[] sps) {
      data = sps;
      int profile = bits(8);
      constraintSet5 = (bits(8) & 4) != 0;
      level = bits(8);
      number();
      if (Arrays.asList(100, 110, 122, 244, 44, 83, 86, 118, 128, 138, 139, 134).contains(profile)) {
         int chroma = number();
         if (chroma == 3)
            bits(1);
         number();
         number();
         bits(1);
         if (bits(1) == 1) {
            for (int i = 0; i < (chroma == 3 ? 12 : 8); ++i) {
               if (bits(1) == 1)
                  skipScalingList(i < 6 ? 16 : 64);
            }
         }
      }
      number();
      int order = number();
      if (order == 0) {
         number();
      } else if (order == 1) {
         bits(1);
         number();
         number();
         for (int n = number(); n > 0; --n)
            number();
      }
      referenceFrames = number();
      bits(1);
      int width = number() + 1, height = number() + 1;
      macroblocks = width * height * (bits(1) == 1 ? 1 : 2);
   }

   private int bits(int n) {
      int v = 0;
      for (; n > 0; --n, ++bit)
         v = v << 1 | data[bit / 8] >> 7 - bit % 8 & 1;
      return v;
   }

   // Exp-Golomb
   private int number() {
      int zeros = 0;
      while (bits(1) == 0) {
         if (++zeros > 31)
            throw new IllegalArgumentException("not a number");
      }
      return (1 << zeros) - 1 + bits(zeros);
   }

   private void skipScalingList(int size) {
      int last = 8, next = 8;
      for (int i = 0; i < size && next != 0; ++i) {
         int n = number();
         next = last + (n % 2 == 1 ? (n + 1) / 2 : -n / 2) & 0xff;
         if (next != 0)
            last = next;
      }
   }

   /** ffmpeg giving the video as it is, with start codes. */
   static List<String> command(String ffmpeg, File in, int stream) {
      return Arrays.asList(ffmpeg, "-hide_banner", "-v", "error", "-nostdin", "-i", in.getPath(), "-map", "0:" + stream,
         "-c", "copy", "-bsf:v", "h264_mp4toannexb", "-frames:v", "300", "-f", "h264", "pipe:1");
   }

   /** @return the first one in a video with start codes, or null if there is none */
   static H264Header read(InputStream in) throws IOException {
      ByteArrayOutputStream unit = null;   // the one that is being read, if it is the right one
      int zeros = 0;
      boolean start = false;
      byte[] b = new byte[1 << 14];
      int total = 0;
      for (int n; total < MOST && (n = in.read(b)) >= 0; total += n) {
         for (int i = 0; i < n; ++i) {
            int v = b[i] & 0xff;
            if (zeros >= 2 && v <= 1 && unit != null)
               return parse(unit.toByteArray());
            if (start) {
               start = false;
               if ((v & 0x1f) == 7)
                  unit = new ByteArrayOutputStream();
            } else if (zeros >= 2 && v == 1) {
               start = true;
            } else if (unit != null && ! (zeros >= 2 && v == 3)) {   // a 3 there only keeps it from looking like a start code
               unit.write(v);
            }
            zeros = v == 0 ? zeros + 1 : 0;
         }
      }
      return unit == null ? null : parse(unit.toByteArray());
   }

   private static H264Header parse(byte[] sps) {
      try {
         return new H264Header(sps);
      } catch (RuntimeException e) {
         return null;   // damaged
      }
   }
}
