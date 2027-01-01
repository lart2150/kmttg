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
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Locale;
import java.util.function.LongConsumer;
import java.util.zip.CRC32;

/**
 * One video as a TiVo offers it to another: the show details, the entry in the
 * recording list and the bytes of the download. Those are a .TiVo header with
 * the details in clear and then a plain transport stream, as a TiVo only
 * decrypts packets that are marked as scrambled. A .TiVo file goes out as it is.
 */
public class PushItem {
   static final String TS = "video/x-tivo-mpeg-ts", PS = "video/x-tivo-mpeg";
   private static final int PACKET = 188;
   static final byte[] NULL_PACKET = new byte[PACKET];
   static {
      Arrays.fill(NULL_PACKET, (byte)0xff);
      NULL_PACKET[0] = 0x47;
      NULL_PACKET[1] = 0x1f;
      NULL_PACKET[3] = 0x10;
   }

   // The recording list has the time as a number of seconds since 1970, which cannot be negative
   private static final Instant EARLIEST = Instant.parse("1970-01-02T12:00:00Z");

   final int id;
   final String format;
   private final VideoInfo info;
   private final File served;           // null if transcode is set
   private final Transcode transcode;
   private final boolean isTivo;
   private final int headLength;
   private final double duration;
   private final boolean hd;
   private Instant start;

   /** A file that goes out as it is: a transport stream, or a .TiVo file. */
   public PushItem(VideoInfo info, File source, File served, double duration, boolean hd) throws IOException {
      this(info, source, served, null, duration, hd);
   }

   /** A file that is converted on the way. */
   public PushItem(VideoInfo info, File source, Transcode transcode, double duration, boolean hd) throws IOException {
      this(info, source, null, transcode, duration, hd);
   }

   // duration is in seconds, 0 if unknown
   private PushItem(VideoInfo info, File source, File served, Transcode transcode, double duration, boolean hd) throws IOException {
      this.info = info;
      this.served = served;
      this.transcode = transcode;
      this.duration = duration > 0 ? duration : 1800;
      this.hd = hd;
      id = madeUp(source.getName());
      isTivo = served != null && isTivoFile(served);
      if (isTivo) {
         byte[] h = new byte[14];
         try (RandomAccessFile f = new RandomAccessFile(served, "r")) {
            f.readFully(h);
         }
         if (h[0] != 'T' || h[1] != 'i' || h[2] != 'V' || h[3] != 'o')
            throw new IOException("not a .TiVo file: " + served);
         format = (h[7] & 0x20) != 0 ? TS : PS;
         headLength = (h[10] & 0xff) << 24 | (h[11] & 0xff) << 16 | (h[12] & 0xff) << 8 | h[13] & 0xff;
         if (headLength < 0 || headLength > served.length() || headLength > 1 << 24)
            throw new IOException("damaged .TiVo header: " + served);
      } else {
         format = TS;
         headLength = 0;
      }
      // Decides the place in My Shows. A movie's own date would put it years back.
      start = ! info.movie && ! info.airDate.isEmpty()
         ? LocalDate.parse(info.airDate).atTime(LocalTime.NOON).toInstant(ZoneOffset.UTC)
         : Instant.ofEpochMilli(source.lastModified()).truncatedTo(ChronoUnit.SECONDS);
      if (start.isBefore(EARLIEST))
         start = EARLIEST;
   }

   /** Puts it at the top of My Shows, as if it was recorded just now. The air date in the details stays. */
   public void recordedNow() {
      start = Instant.now().minusSeconds((long)duration).truncatedTo(ChronoUnit.SECONDS);
   }

   public static boolean isTivoFile(File f) {
      return f.getName().toLowerCase(Locale.ROOT).endsWith(".tivo");
   }

   // Numbers from 900000000 up, to stay clear of real ones
   private static int madeUp(String text) {
      CRC32 crc = new CRC32();
      crc.update(text.getBytes(StandardCharsets.UTF_8));
      return 900000000 + (int)(crc.getValue() % 99999999);
   }

   String recordingId() {
      return "tivo:rc." + id;
   }

   /**
    * Series and program id: the real ones, or made-up ones if there are none.
    * Without any, the recording's page in My Shows is empty. A movie must not
    * get the made-up numbers of a show: the TiVo refuses the copy and breaks
    * the page of the one it already has.
    */
   String[] ids() {
      if (info.hasIds())
         return new String[] {info.seriesId, info.programId};
      String title = info.title.trim().toLowerCase(Locale.ROOT);
      if (info.movie) {
         String series = String.format("MV%010d", madeUp("movie:" + title + ":" + (info.year > 0 ? "" + info.year : "")));
         return new String[] {series, series + String.format("-%010d", madeUp("movie:" + id))};
      }
      String series = String.format("%010d", madeUp(title));
      boolean episode = ! info.episodeTitle.isEmpty() || info.hasEpisodeNumber();
      return new String[] {"SH" + series, (episode ? "EP" : "SH") + series + String.format("-%010d", id)};
   }

   private static String number(String s) {
      return "" + Long.parseLong(s);
   }

   private static String el(String tag, Object value) {
      String v = value == null ? "" : value.toString().replaceAll("[\\x00-\\x08\\x0b\\x0c\\x0e-\\x1f\\ufffe\\uffff]", "");
      if (v.isEmpty())
         return "";
      return "<" + tag + ">" + v.replace("&", "&amp;").replace(">", "&gt;").replace("<", "&lt;") + "</" + tag + ">";
   }

   /** The show details. Repeated in the file header, this is what the recording ends up with. */
   String detailsXml() {
      String[] ids = ids();
      boolean movie = info.movie;
      String dur = "PT" + Math.max(1, Math.round(duration)) + "S";
      String air = ! info.airDate.isEmpty() ? info.airDate + "T12:00:00Z" : movie && info.year > 0 ? info.year + "-01-01T00:00:00Z" : "";
      // A real movie recording has isEpisode true and isEpisodic false; showType alone decides which it is
      boolean episode = movie || ! info.episodeTitle.isEmpty() || info.hasEpisodeNumber();
      String program = "<program><vActor/><vAdvisory/><vChoreographer/>" + el("description", info.description) + "<vDirector/>"
         + (! movie && info.hasEpisodeNumber() ? el("episodeNumber", String.format("%d%02d", info.season, info.episode)) : "")
         + el("episodeTitle", movie ? "" : info.episodeTitle)
         + "<vExecProducer/><vProgramGenre/><vGuestStar/><vHost/>" + el("isEpisode", episode)
         + (movie ? el("movieRunTime", dur) + el("movieYear", info.year > 0 ? info.year : "") : "") + el("originalAirDate", air)
         + "<vProducer/><series>" + el("isEpisodic", ! movie) + "<vSeriesGenre/>" + el("seriesTitle", info.title)
         + el("uniqueId", ids[0]) + "</series>"
         + (movie ? "<showType value=\"8\">MOVIE</showType>" : "<showType value=\"5\">SERIES</showType>")
         + el("title", info.title) + "<vWriter/>" + el("uniqueId", ids[1]) + "</program>";
      String showing = "<showingBits value=\"4099\"/>" + el("time", start) + el("duration", dur) + program;
      String[] types = {"TvPgdRecording", "TvBusDuration", "TvPgdShowing", "TvDbShowingBit", "TvBusDateTime", "TvPgdProgram",
         "TvPgdSeries", "TvDbShowType"};
      String base = "http://tivo.com/developer/xml/idl/", bus = "TvBusMarshalledStruct";
      StringBuilder ns = new StringBuilder(), schema = new StringBuilder(base + bus + " " + bus + ".xsd");
      for (String t : types) {
         ns.append(" xmlns:").append(t).append("=\"").append(base).append(t).append("\"");
         schema.append(" ").append(base).append(t).append(" ").append(t).append(".xsd");
      }
      return "<?xml version=\"1.0\" encoding=\"utf-8\"?><" + bus + ":TvBusEnvelope xmlns:xs=\"http://www.w3.org/2001/XMLSchema-instance\""
         + " xmlns:" + bus + "=\"" + base + bus + "\"" + ns + " xs:schemaLocation=\"" + schema + "\" xs:type=\"TvPgdRecording:TvPgdRecording\">"
         + el("recordedDuration", dur) + "<vActualShowing><element>" + showing + "</element></vActualShowing><vBookmark/><showing>"
         + showing + "</showing>" + el("startTime", start) + el("stopTime", start.plusSeconds((long)duration))
         + "</" + bus + ":TvBusEnvelope>";
   }

   /** The entry in the recording list. */
   String itemXml(String host, int httpPort, int httpsPort) throws IOException {
      String[] ids = ids();
      long t = start.getEpochSecond(), ms = (long)(duration * 1000);
      String time = "0x" + Long.toHexString(t).toUpperCase(Locale.ROOT);
      String name = info.title.replaceAll("[^A-Za-z0-9 ]", "");
      // Format in our own URL makes the TiVo read it as that, without asking what we have
      String url = "http://" + host + ":" + httpPort + "/download/"
         + (name.trim().isEmpty() ? "video" : URLEncoder.encode(name, "UTF-8").replace("+", "%20"))
         + ".TiVo?Container=%2FNowPlaying&id=" + id + "&Format=" + format;
      return "<Item><Details>" + el("ContentType", PS) + el("SourceFormat", PS) + el("Title", info.title) + el("SourceSize", size())
         + el("Duration", ms) + el("CaptureDate", time) + el("ShowingDuration", ms) + el("StartPadding", 0) + el("EndPadding", 0)
         + el("ShowingStartTime", time) + el("EpisodeTitle", info.movie ? "" : info.episodeTitle) + el("Description", info.description)
         + el("SourceChannel", info.channel.isEmpty() ? "0" : info.channel)
         + el("SourceStation", info.callsign.isEmpty() ? "FILE" : info.callsign)
         + el("ProgramId", ids[1]) + el("SeriesId", ids[0])
         + el("ProgramServerId", number(ids[1].substring(13))) + el("SeriesServerId", number(ids[0].substring(2)))
         + el("HighDefinition", hd ? "Yes" : "No") + el("InProgress", "No") + el("ByteOffset", 0) + el("StreamingPermission", "Yes")
         + el("TivoRecordingId", recordingId()) + el("ShowingBits", 4099) + el("SourceType", 1)
         + "</Details><Links><Content>" + el("Url", url) + el("ContentType", PS) + el("AcceptsParams", "No")
         + "</Content><TiVoVideoDetails>" + el("Url", "https://" + host + ":" + httpsPort + "/TiVoVideoDetails?id=" + id)
         + "<ContentType>text/xml</ContentType><AcceptsParams>No</AcceptsParams></TiVoVideoDetails></Links></Item>";
   }

   /** What goes before the video. */
   byte[] head() throws IOException {
      if (! isTivo)
         return header(detailsXml());
      byte[] h = new byte[headLength];
      try (RandomAccessFile f = new RandomAccessFile(served, "r")) {
         f.readFully(h);
      }
      return h;
   }

   /** A .TiVo header with the details as chunks 1 and 2, and flag 0x20 for a transport stream. */
   static byte[] header(String xml) throws IOException {
      byte[] data = xml.getBytes(StandardCharsets.UTF_8);
      int padded = data.length + 4 + (4 - data.length % 4) % 4;
      int total = (16 + 2 * (12 + padded) + 1023) / 1024 * 1024;
      ByteArrayOutputStream bytes = new ByteArrayOutputStream(total);
      DataOutputStream out = new DataOutputStream(bytes);
      out.writeBytes("TiVo");
      out.writeShort(4);
      out.writeShort(0x2D);
      out.writeShort(0);
      out.writeInt(total);
      out.writeShort(2);
      for (int chunk = 1; chunk <= 2; ++chunk) {
         out.writeInt(padded + 12);
         out.writeInt(data.length);
         out.writeShort(chunk);
         out.writeShort(0);
         out.write(data);
         out.write(new byte[padded - data.length]);
      }
      return Arrays.copyOf(bytes.toByteArray(), total);
   }

   /** Bytes of video, without the header. */
   public long videoSize() {
      return transcode != null ? transcode.getSize() : served.length() - headLength;
   }

   long size() throws IOException {
      return videoSize() + (isTivo ? headLength : head().length);
   }

   private InputStream open(long from) throws IOException {
      if (transcode != null)
         return transcode.start(from);
      FileInputStream f = new FileInputStream(served);
      f.getChannel().position(headLength + from);
      return f;
   }

   /**
    * Send part of the video, header not counted. The TiVo ends the copy at the
    * first packet without a sync byte, so those go out as null packets.
    * @param progress gets the number of bytes after each write
    * @return the number of packets replaced
    */
   int sendVideo(OutputStream out, long from, long count, LongConsumer progress) throws IOException {
      int skip = format == TS ? (int)(from % PACKET) : 0, bad = 0;
      byte[] buf = new byte[PACKET * (transcode != null ? 350 : 1400)];
      try (InputStream in = open(from - skip)) {
         while (count > 0) {
            int n = 0, r;
            while (n < buf.length && (r = in.read(buf, n, buf.length - n)) > 0)
               n += r;
            if (n <= skip)
               throw new IOException("the video ended early");
            if (format == TS) {
               for (int i = 0; i + PACKET <= n; i += PACKET) {
                  if (buf[i] != 0x47) {
                     System.arraycopy(NULL_PACKET, 0, buf, i, PACKET);
                     bad++;
                  }
               }
            }
            int len = (int)Math.min(n - skip, count);
            out.write(buf, skip, len);
            progress.accept(len);
            count -= len;
            skip = 0;
         }
      }
      return bad;
   }
}
