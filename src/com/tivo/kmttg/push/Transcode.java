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
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.LinkedList;
import java.util.List;

import com.tivo.kmttg.util.log;

/**
 * A video that ffmpeg makes while the TiVo downloads it. The TiVo has to be
 * told the exact size first: it stalls on a chunked reply, as it takes out the
 * chunk sizes twice, and gives up on a copy that gets 11 percent larger than
 * announced. So the size is either counted in a run of its own, or a limit
 * that the video is filled up to with null packets.
 *
 * A broken copy goes on from the last part, which is kept in memory while
 * ffmpeg waits. Running it again and leaving out the first part is only right
 * for video that is copied: libx264 and libx265 give different bytes every time
 * once they reach their maxrate.
 */
public class Transcode {
   private static final int PACKET = 188;
   // Far more than what can be on its way to the TiVo when the connection breaks
   private static final int KEEP = 32 << 20;

   private volatile List<String> command, fallback;
   private final double duration;
   private final boolean repeatable;
   private final int keep;
   private long size;
   private volatile Run run = null;
   private volatile int percent = 0;
   private volatile String error = null;

   /**
    * @param command has to write the video to stdout and "-progress" to stderr
    * @param duration in seconds, for the percentage
    * @param limit the most bytes it can give, or 0 to have {@link #measure} find out. That needs the same bytes every time.
    * @param fallback used instead if the first command fails before it gives anything, or null. Has to stay under the same limit.
    */
   public Transcode(List<String> command, double duration, long limit, List<String> fallback) {
      this(command, duration, limit, fallback, KEEP);
   }

   Transcode(List<String> command, double duration, long limit, List<String> fallback, int keep) {
      this.command = command;
      this.duration = duration;
      this.fallback = fallback;
      this.keep = keep;
      repeatable = limit <= 0;
      size = (limit + PACKET - 1) / PACKET * PACKET;
   }

   /** Run ffmpeg to find the exact size, unless a limit was given. */
   public void measure() throws IOException {
      if (size > 0)
         return;
      size = Long.MAX_VALUE;
      long n = 0;
      byte[] b = new byte[1 << 16];
      try (InputStream in = start(0)) {
         int r;
         while ((r = in.read(b, 0, b.length)) >= 0)
            n += r;
      } finally {
         stop();
         size = n;
         percent = 0;
      }
   }

   public long getSize() {
      return size;
   }

   public int getPercent() {
      return percent;
   }

   /** Why ffmpeg failed, or null if it did not. */
   public String getError() {
      return error;
   }

   /**
    * The video from this byte on, up to exactly the announced size. An older
    * stream ends. Goes on with the ffmpeg that is running if it can.
    */
   synchronized InputStream start(long from) throws IOException {
      Run r = run;
      InputStream in = r == null ? null : r.open(from);
      if (in != null)
         return in;
      if (from > 0 && ! repeatable) {
         error = "the TiVo went back too far after an interruption, and converted video cannot be made again exactly";
         throw new IOException(error);
      }
      stop();
      r = new Run();
      run = r;
      in = r.open(0);
      byte[] b = new byte[1 << 16];
      while (from > 0) {
         int n = in.read(b, 0, (int)Math.min(b.length, from));
         if (n < 0)
            throw new IOException("asked for more than there is");
         from -= n;
      }
      return in;
   }

   // Not synchronized: start can be waiting for ffmpeg
   public void stop() {
      Run r = run;
      run = null;
      if (r != null)
         r.stop();
   }

   /** One ffmpeg, and the last part of what it gave. */
   private class Run {
      private final byte[] recent = new byte[(int)Math.min(keep, Math.max(PACKET, size))];   // byte n is at n % length
      private final LinkedList<String> messages = new LinkedList<String>();
      private volatile Process process;
      private volatile boolean stopped = false;
      private Thread reader;
      private long position = 0;
      private boolean filling = false, failed = false;
      private InputStream current = null;

      Run() throws IOException {
         launch();
      }

      private void launch() throws IOException {
         final Process p = new ProcessBuilder(command).start();
         process = p;
         if (stopped)
            p.destroy();
         p.getOutputStream().close();
         reader = new Thread(() -> readMessages(p), "ffmpeg messages");
         reader.setDaemon(true);
         reader.start();
      }

      // Null if that part is not there any more
      synchronized InputStream open(final long from) {
         if (failed || stopped || from > position || from < position - recent.length)
            return null;
         current = new InputStream() {
            private long at = from;

            @Override public int read() throws IOException {
               byte[] b = new byte[1];
               return read(b, 0, 1) < 0 ? -1 : b[0] & 0xff;
            }

            @Override public int read(byte[] b, int off, int len) throws IOException {
               if (len == 0)
                  return 0;
               synchronized (Run.this) {
                  if (current != this)
                     throw new IOException("the TiVo asked again");
                  // At most one part of recent, as it wraps around
                  int i = (int)(at % recent.length);
                  len = Math.min(len, recent.length - i);
                  if (at == position && ! produce(i, len))
                     return -1;
                  len = (int)Math.min(len, position - at);
                  System.arraycopy(recent, i, b, off, len);
                  at += len;
                  return len;
               }
            }
         };
         return current;
      }

      // The next bytes, from ffmpeg or to fill up. False at the end.
      private boolean produce(int i, int len) throws IOException {
         while (! filling) {
            int n = process.getInputStream().read(recent, i, len);
            if (n >= 0) {
               position += n;
               if (position > size)
                  throw fail("the video got larger than expected");
               return true;
            }
            // The end of the output is only the end of the video if ffmpeg says it went well
            boolean ended = ended();
            if (ended && position > 0) {
               filling = true;
            } else if (position == 0 && fallback != null && ! stopped) {
               log.warn("The encoder failed, so software takes over: " + (ended ? "it gave no video" : messages()));
               command = fallback;
               fallback = null;
               log.print(String.join(" ", command));
               launch();
            } else {
               throw fail(ended ? "ffmpeg gave no video" : messages());
            }
         }
         if (position == size || size == Long.MAX_VALUE)
            return false;
         len = (int)Math.min(len, size - position);
         for (int k = 0; k < len; ++k)
            recent[i + k] = PushItem.NULL_PACKET[(int)((position + k) % PACKET)];
         position += len;
         return true;
      }

      private boolean ended() {
         try {
            int code = process.waitFor();
            reader.join(5000);
            return code == 0;
         } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
         }
      }

      private String messages() {
         synchronized (messages) {
            return messages.isEmpty() ? "ffmpeg failed" : String.join("\n", messages);
         }
      }

      private IOException fail(String why) {
         failed = true;
         // Not if it was stopped on purpose
         if (! stopped)
            error = why;
         process.destroy();
         return new IOException(why);
      }

      void stop() {
         stopped = true;
         process.destroy();
      }

      private void readMessages(Process p) {
         try (BufferedReader in = new BufferedReader(new InputStreamReader(p.getErrorStream()))) {
            String line;
            while ((line = in.readLine()) != null) {
               if (line.matches("out_time_us=\\d+") || line.matches("out_time_ms=\\d+")) {
                  // Both are microseconds; old versions only have the second
                  if (duration > 0 && ! stopped)
                     percent = (int)Math.min(100, Long.parseLong(line.substring(12)) / 10000 / duration);
               } else if (! line.matches("[a-z0-9_]+=.*")) {
                  synchronized (messages) {
                     messages.add(line);
                     if (messages.size() > 5)
                        messages.removeFirst();
                  }
               }
            }
         } catch (IOException e) {
            // Stopped
         }
      }
   }
}
