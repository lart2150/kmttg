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

/**
 * What the TiVos that a video is meant for can play. Video outside of these
 * limits is converted. For the Mini and the Bolt every limit is the largest
 * value that was seen to play, not what the hardware is sold for: a TiVo copies
 * anything, and then shows black or stutters. The ones that say "not tested"
 * come from reading the software of those TiVos, and their bitrates are careful
 * guesses.
 *
 * All of them want H.264 and HEVC with 4:2:0 color, H.264 with 8 bits, and no
 * more than 60 frames per second.
 */
public enum Compatibility {
   /** A Mini plays what is on its Bolt, so this is right for both. */
   MINI("TiVo Mini (A93) and Bolt (849)", false, 1088, 32768, 0, 30000),
   /** HEVC of 10 bits and 4000 wide broke the picture of everything after it, until the Bolt was restarted. */
   BOLT("TiVo Bolt (849) only", true, 1200, 0, 0, 62000),
   /** Has the same decoder firmware and the same memory for it as the Mini. */
   ROAMIO("TiVo Roamio (not tested)", false, 1088, 32768, 0, 30000),
   /** An older decoder, probably made for level 4.1: 1080p up to 30 frames per second, or 720p with 60. The bitrate is a full antenna channel. */
   PREMIERE("TiVo Premiere (not tested)", false, 1088, 32768, 245760, 20000),
   /** To find out what another TiVo plays. Only what a transport stream has no name for is still converted, as VP9 and AV1. */
   EVERYTHING("Copy everything (for testing)", true, 0, 0, 0, 0);

   /** Shown with {@link #EVERYTHING}. */
   public static final String WARNING = "For testing only: nothing is checked. Some video can freeze a TiVo or spoil its picture until it is restarted.";

   private final String label;
   /** Whether it plays HEVC, which is then also an option for converted video. */
   public final boolean hevc;
   static final int WIDTH = 1920, HEVC_WIDTH = 3840, HEVC_HEIGHT = 2176;
   final int height;           // of H.264. Like the others, 0 if anything goes.
   final int referenceBlocks;  // macroblocks in all the H.264 reference frames together, 0 if it does not matter
   final int blockRate;        // macroblocks per second, 0 if only the frames per second matter
   final int rate;             // kbit/s of the whole file, so with the sound

   Compatibility(String label, boolean hevc, int height, int referenceBlocks, int blockRate, int rate) {
      this.label = label;
      this.hevc = hevc;
      this.height = height;
      this.referenceBlocks = referenceBlocks;
      this.blockRate = blockRate;
      this.rate = rate;
   }

   @Override public String toString() {
      return label;
   }

   /** The one with this name(), or the one that suits the most TiVos if there is none. */
   public static Compatibility of(String name) {
      for (Compatibility c : values()) {
         if (c.name().equals(name))
            return c;
      }
      return MINI;
   }
}
