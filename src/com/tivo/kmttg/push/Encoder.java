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
import java.util.Arrays;
import java.util.List;

/**
 * What can make the new video if one has to be converted, and its ffmpeg
 * options. All of them aim for constant quality with a limit on the bitrate,
 * as the TiVo has to be told the size before the video is made. The obvious
 * constant quality modes of the hardware encoders have no such limit: AMF qvbr
 * and cqp, NVENC constqp and QSV ICQ all go far over it on noisy video.
 *
 * NVIDIA and Intel get their best preset. AMD gets the middle one: with the best
 * one an RX 6700 XT was slower than x264, about twice real time at 1080p60.
 */
public enum Encoder {
   X264("H.264, CPU", "libx264", false),
   NVENC_H264("H.264, NVIDIA GPU", "h264_nvenc", false),
   QSV_H264("H.264, Intel GPU", "h264_qsv", false),
   AMF_H264("H.264, AMD GPU", "h264_amf", false),
   X265("H.265 (HEVC), CPU", "libx265", true),
   NVENC_HEVC("H.265 (HEVC), NVIDIA GPU", "hevc_nvenc", true),
   QSV_HEVC("H.265 (HEVC), Intel GPU", "hevc_qsv", true),
   AMF_HEVC("H.265 (HEVC), AMD GPU", "hevc_amf", true);

   /** On the CRF scale: 6 more is about half the size. */
   public static final int BEST = 14, WORST = 30, DEFAULT_QUALITY = 20;

   private final String label;
   final String ffmpegName;
   public final boolean hevc;

   Encoder(String label, String ffmpegName, boolean hevc) {
      this.label = label;
      this.ffmpegName = ffmpegName;
      this.hevc = hevc;
   }

   @Override public String toString() {
      return label;
   }

   /** The one with this name(), or software H.264 if there is none. */
   public static Encoder of(String name) {
      for (Encoder e : values()) {
         if (e.name().equals(name))
            return e;
      }
      return X264;
   }

   public boolean isSoftware() {
      return this == X264 || this == X265;
   }

   /** ffmpeg has no way to give captions to AMD's encoders. */
   public boolean losesCaptions() {
      return this == AMF_H264 || this == AMF_HEVC;
   }

   /** The software encoder for the same kind of video. */
   public Encoder software() {
      return hevc ? X265 : X264;
   }

   /** The H.264 encoder of the same make. */
   public Encoder h264() {
      return hevc ? values()[ordinal() - X265.ordinal()] : this;
   }

   /**
    * @param rate the most kbit/s it may give, over a few seconds
    * @param fps 0 if unknown
    */
   List<String> options(int quality, int rate, double fps) {
      // A keyframe about every 2 s: the TiVo lists the time of the last one as the length
      String gop = "" + (fps > 0 ? Math.max(1, Math.round(Math.min(fps, 120) * 2)) : 48);
      String q = "" + quality;
      // Not measured on NVIDIA and Intel hardware, so with some room
      int limit = this == X264 || this == X265 || this == AMF_H264 || this == AMF_HEVC ? rate : rate * 9 / 10;
      List<String> c = new ArrayList<String>(Arrays.asList("-c:v", ffmpegName));
      if (this == NVENC_H264 || this == AMF_H264)
         c.addAll(Arrays.asList("-profile:v", "high"));   // they take main
      switch (this) {
         case X264:
            c.addAll(Arrays.asList("-preset", "veryfast", "-crf", q, "-force_key_frames", "expr:gte(t,n_forced*2)"));
            break;
         case X265:
            // The ffmpeg that comes with kmttg does not pass maxrate and bufsize on to x265
            c.addAll(Arrays.asList("-preset", "veryfast", "-crf", q, "-x265-params", "keyint=" + gop + ":open-gop=0:vbv-maxrate="
               + limit + ":vbv-bufsize=" + limit * 2 + ":log-level=error"));
            break;
         case NVENC_H264:
         case NVENC_HEVC:
            // The best preset is called p7 now, but slow means the same in old and new versions
            c.addAll(Arrays.asList("-preset", "slow", "-rc", "vbr", "-cq", q, "-b:v", "0", "-g", gop));
            break;
         case QSV_H264:
            // Quality, bitrate and a higher maxrate together select QVBR. Old versions take ICQ, which EncoderCheck finds out.
            c.addAll(Arrays.asList("-preset", "veryslow", "-look_ahead", "0", "-global_quality:v", q, "-b:v", rate * 8 / 10 + "k", "-g", gop));
            break;
         case QSV_HEVC:
            // Without idr_interval only the first keyframe is a real one
            c.addAll(Arrays.asList("-preset", "veryslow", "-global_quality:v", q, "-b:v", rate * 8 / 10 + "k", "-g", gop, "-idr_interval", "1"));
            break;
         // Its qvbr ignores the limit. A lowest quantizer has the same effect: no more bits than the quality needs.
         // Skipping frames only happens where even the worst quality is over the limit.
         case AMF_H264:
            c.addAll(Arrays.asList("-quality", "balanced", "-rc", "vbr_peak", "-qmin", q, "-frame_skipping", "1", "-b:v", rate * 9 / 10 + "k", "-g", gop));
            break;
         case AMF_HEVC:
            c.addAll(Arrays.asList("-quality", "balanced", "-rc", "vbr_peak", "-min_qp_i", q, "-min_qp_p", q, "-skip_frame", "1", "-b:v", rate * 9 / 10 + "k", "-g", gop));
            break;
      }
      c.addAll(Arrays.asList("-maxrate", limit + "k", "-bufsize", limit * 2 + "k", "-pix_fmt", isSoftware() ? "yuv420p" : "nv12"));
      // Closed captions, off by default. An old ffmpeg without it for libx265 only gives a warning.
      if (isSoftware())
         c.addAll(Arrays.asList("-a53cc", "1"));
      // AMD sets constraint_set5_flag (no B frames). A Mini then decodes nothing: black, silent and stuck at the start.
      if (this == AMF_H264)
         c.addAll(Arrays.asList("-bsf:v", "h264_metadata=zero_new_constraint_set_flags=1"));
      return c;
   }
}
