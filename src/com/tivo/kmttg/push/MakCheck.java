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

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;

import net.straylightlabs.tivolibre.TivoDecoder;

/**
 * Whether a .TiVo file belongs to a media access key. A TiVo copies a file of
 * someone else without complaint and then cannot play it.
 */
public class MakCheck {
   /**
    * Decrypts the show details at the start of the file, which only takes
    * milliseconds. One part of them is not encrypted, the others are only
    * readable with the right key.
    * @return false if the key is probably wrong. Not certainly, as TiVos
    * sometimes write details that cannot be parsed.
    */
   public static boolean seemsToFit(File tivoFile, String mak) throws IOException {
      try (InputStream in = new BufferedInputStream(new FileInputStream(tivoFile))) {
         TivoDecoder decoder = new TivoDecoder.Builder().input(in).output(new ByteArrayOutputStream()).mak(mak).build();
         return decoder.decodeMetadata() && decoder.getMetadata().size() > 1;
      }
   }
}
