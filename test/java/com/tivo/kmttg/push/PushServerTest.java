package com.tivo.kmttg.push;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.List;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The server asked the way a TiVo does, on this machine and without mDNS. */
class PushServerTest {
   @TempDir Path dir;
   private PushItem item;
   private PushServer server;
   private byte[] video;

   @BeforeEach void start() throws Exception {
      video = new byte[188 * 5000];
      for (int i=0; i<video.length; ++i)
         video[i] = i % 188 == 0 ? 0x47 : (byte)(i * 31);
      File source = dir.resolve("Father Brown - s08e09 - House 2020-01-16.mp4").toFile(), ts = dir.resolve("x.ts").toFile();
      Files.write(ts.toPath(), video);
      VideoInfo v = VideoInfo.fromName(source.getName());
      v.episodeTitle = "House & <Home>";
      v.seriesId = "SH0265039095";
      v.programId = "EP0265039095-0422721386";
      item = new PushItem(v, source, ts, 100.4, true);
      server = new PushServer(item, InetAddress.getByName("127.0.0.1"));
      server.startServers();
   }

   @AfterEach void stop() {
      server.close();
   }

   private byte[] get(boolean tls, String path, String more) throws Exception {
      TrustManager any = new X509TrustManager() {
         public void checkClientTrusted(X509Certificate[] c, String s) {}
         public void checkServerTrusted(X509Certificate[] c, String s) {
            try {
               assertTrue(c[0].getExtendedKeyUsage().contains("1.3.6.1.5.5.7.3.1"));
            } catch (java.security.cert.CertificateException e) {
               throw new RuntimeException(e);
            }
         }
         public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
         }
      };
      SSLContext c = SSLContext.getInstance("TLS");
      c.init(null, new TrustManager[] {any}, null);
      try (Socket s = tls ? c.getSocketFactory().createSocket("127.0.0.1", server.getHttpsPort())
                          : new Socket("127.0.0.1", server.getHttpPort())) {
         s.getOutputStream().write(("GET " + path + " HTTP/1.1\r\nHost: x\r\n" + more + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
         return s.getInputStream().readAllBytes();
      }
   }

   private static int bodyStart(byte[] reply) {
      return new String(reply, StandardCharsets.ISO_8859_1).indexOf("\r\n\r\n") + 4;
   }

   private static String text(byte[] reply) {
      return new String(reply, StandardCharsets.UTF_8);
   }

   private static void assertXml(byte[] reply) throws Exception {
      byte[] body = Arrays.copyOfRange(reply, bodyStart(reply), reply.length);
      DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(new java.io.ByteArrayInputStream(body));
   }

   @Test void theTsnComesFromTheMakButDoesNotGiveItAway() throws Exception {
      String tsn = PushServer.makeTsn("1234567890");
      assertTrue(tsn.matches("84900010000[0-9A-F]{4}"), tsn);
      assertEquals(tsn, PushServer.makeTsn("1234567890"));
      assertFalse(tsn.equals(PushServer.makeTsn("1234567891")));
   }

   @Test void answersTheQuestions() throws Exception {
      byte[] r = get(true, "/TiVoConnect?Command=QueryItem&Url=http%3A%2F%2Fa%2Fb%3FContainer%3D%2FNowPlaying%26id%3D%2FServer%2F"
         + "Recording.tivo.trio.tivo%3Arc." + item.id + "&SerialNum=1", "");
      assertXml(r);
      assertTrue(text(r).contains("Format=video/x-tivo-mpeg-ts</Url>"), text(r));
      assertTrue(text(r).contains("<ProgramServerId>422721386</ProgramServerId>"));
      assertTrue(text(r).contains("<SourceSize>" + item.size() + "</SourceSize>"));
      r = get(true, "/TiVoVideoDetails?id=" + item.id, "");
      assertXml(r);
      assertTrue(text(r).contains("<episodeTitle>House &amp; &lt;Home&gt;</episodeTitle>"));
      assertTrue(text(r).contains("<uniqueId>EP0265039095-0422721386</uniqueId>"));
      assertXml(get(true, "/TiVoConnect?Command=QueryFormats", ""));
      assertTrue(text(get(false, "/download/x.TiVo?id=1", "")).startsWith("HTTP/1.1 404"));
      assertTrue(text(get(false, "/../config.ini", "")).startsWith("HTTP/1.1 404"));
   }

   @Test void downloadIsHeaderThenVideoAndResumesWithoutHeader() throws Exception {
      byte[] r = get(false, "/download/x.TiVo?Container=%2FNowPlaying&id=" + item.id + "&Format=video%2Fx-tivo-mpeg-ts", "Range: bytes=0-\r\n");
      int at = bodyStart(r), head = item.head().length;
      assertTrue(text(r).startsWith("HTTP/1.1 206"));
      assertTrue(text(Arrays.copyOf(r, at)).contains("Content-Type: video/x-tivo-mpeg\r\n"));
      assertEquals(item.size(), r.length - at);
      assertArrayEquals(item.head(), Arrays.copyOfRange(r, at, at + head));
      assertArrayEquals(video, Arrays.copyOfRange(r, at + head, r.length));
      assertTrue(server.isFinished());
      r = get(false, "/download/x.TiVo?id=" + item.id, "Range: bytes=300001-\r\n");
      assertArrayEquals(Arrays.copyOfRange(video, 300001, video.length), Arrays.copyOfRange(r, bodyStart(r), r.length));
      assertEquals(video.length, server.getPosition());
   }

   /** Stands in for ffmpeg: writes a file to stdout, then exits with a code. */
   public static class Cat {
      public static void main(String[] a) throws Exception {
         System.err.println("out_time_ms=50000000");
         System.err.println("some message");
         Files.copy(new File(a[0]).toPath(), System.out);
         System.out.flush();
         System.exit(Integer.parseInt(a[1]));
      }
   }

   private List<String> cat(String file, int exitCode) {
      return Arrays.asList(System.getProperty("java.home") + "/bin/java", "-cp", System.getProperty("java.class.path"),
         Cat.class.getName(), dir.resolve(file).toString(), "" + exitCode);
   }

   private Transcode stream(int exitCode, long limit) throws Exception {
      return stream(new Transcode(cat("x.ts", exitCode), 100, limit, null));
   }

   private Transcode stream(Transcode t) throws Exception {
      server.close();
      item = new PushItem(VideoInfo.fromName("Show - s01e01 - X.mkv"), dir.resolve("x.ts").toFile(), t, 100, true);
      server = new PushServer(item, InetAddress.getByName("127.0.0.1"));
      server.startServers();
      return t;
   }

   private byte[] body(String range) throws Exception {
      byte[] r = get(false, "/download/x.TiVo?id=" + item.id, range);
      if (r.length == 0)
         return r;   // hung up at once
      return Arrays.copyOfRange(r, bodyStart(r), r.length);
   }

   @Test void convertedVideoIsFilledUpToTheAnnouncedSize() throws Exception {
      Transcode t = stream(0, video.length + 1000);
      byte[] body = body("Range: bytes=0-\r\n");
      int head = item.head().length;
      assertEquals(item.size(), body.length);
      assertEquals(0, t.getSize() % 188);
      assertArrayEquals(video, Arrays.copyOfRange(body, head, head + video.length));
      for (int i = head + video.length; i < body.length; i += 188)
         assertArrayEquals(PushItem.NULL_PACKET, Arrays.copyOfRange(body, i, i + 188));
      assertTrue(server.isFinished());
      assertNull(t.getError());
      byte[] rest = body("Range: bytes=300001-\r\n");
      assertArrayEquals(Arrays.copyOfRange(body, head + 300001, body.length), rest);
   }

   @Test void measuredVideoHasItsExactSize() throws Exception {
      Transcode t = stream(0, 0);
      t.measure();
      assertEquals(video.length, t.getSize());
      byte[] body = body("");
      assertArrayEquals(video, Arrays.copyOfRange(body, item.head().length, body.length));
   }

   @Test void failedConversionIsNotMistakenForTheEnd() throws Exception {
      Transcode t = stream(1, video.length + 1000);
      assertTrue(body("").length < item.size());
      assertFalse(server.isFinished());
      assertEquals("some message", t.getError());
      Transcode m = stream(1, 0);
      assertThrows(java.io.IOException.class, m::measure);
   }

   @Test void videoOverTheLimitFails() throws Exception {
      Transcode t = stream(0, video.length - 1880);
      body("");
      assertFalse(server.isFinished());
      assertNotNull(t.getError());
   }

   // Converted video differs every time, so it has to come from the same ffmpeg. Here a second one cannot start.
   @Test void resumesFromMemory() throws Exception {
      List<String> command = new java.util.ArrayList<String>(cat("x.ts", 0));
      Transcode t = stream(new Transcode(command, 100, video.length, null));
      byte[] first = new byte[400000];
      try (java.io.InputStream old = t.start(0)) {
         assertEquals(first.length, old.readNBytes(first, 0, first.length));
         command.clear();
         byte[] rest = t.start(300001).readAllBytes();
         assertArrayEquals(Arrays.copyOfRange(video, 300001, video.length), rest);
         assertThrows(java.io.IOException.class, old::read, "the old connection must not take bytes from the new one");
      }
      assertNull(t.getError());
      t.stop();
   }

   @Test void neverContinuesConvertedVideoFromAnotherRun() throws Exception {
      Transcode t = stream(new Transcode(cat("x.ts", 0), 100, video.length, null, 188 * 100));
      byte[] body = body("Range: bytes=0-\r\n");
      assertArrayEquals(video, Arrays.copyOfRange(body, item.head().length, body.length));
      assertEquals(0, body("Range: bytes=300001-\r\n").length);
      assertTrue(t.getError().contains("cannot be made again"), t.getError());
      // Copied video is the same every time
      Transcode m = stream(new Transcode(cat("x.ts", 0), 100, 0, null, 188 * 100));
      m.measure();
      body("");
      assertArrayEquals(Arrays.copyOfRange(video, 300001, video.length), body("Range: bytes=300001-\r\n"));
   }

   @Test void softwareTakesOverIfTheEncoderDoesNotStart() throws Exception {
      Files.write(dir.resolve("empty.ts"), new byte[0]);
      for (int code = 0; code < 2; ++code) {
         Transcode t = stream(new Transcode(cat("empty.ts", code), 100, video.length + 1000, cat("x.ts", 0)));
         byte[] body = body("");
         int head = item.head().length;
         assertArrayEquals(video, Arrays.copyOfRange(body, head, head + video.length));
         assertTrue(server.isFinished());
         assertNull(t.getError());
      }
      // Not once something was sent
      Transcode t = stream(new Transcode(cat("x.ts", 1), 100, video.length + 1000, cat("x.ts", 0)));
      body("");
      assertFalse(server.isFinished());
      assertEquals("some message", t.getError());
      // Nothing at all is not a video of null packets
      Transcode none = stream(new Transcode(cat("empty.ts", 0), 100, video.length, null));
      body("");
      assertFalse(server.isFinished());
      assertNotNull(none.getError());
   }

   @Test void damagedPacketsBecomeNullPackets() throws Exception {
      byte[] bad = video.clone();
      bad[188 * 7] = 0;
      Files.write(dir.resolve("x.ts"), bad);
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      assertEquals(1, item.sendVideo(out, 0, bad.length, n -> {}));
      assertEquals(0x1f, out.toByteArray()[188 * 7 + 1]);
      assertEquals(bad.length, out.size());
   }

   @Test void headerLayout() throws Exception {
      ByteBuffer h = ByteBuffer.wrap(item.head());
      assertEquals(0, h.capacity() % 1024);
      assertEquals(0x5469566f, h.getInt(0));
      assertEquals(0x2D, h.getShort(6));
      assertEquals(h.capacity(), h.getInt(10));
      assertEquals(2, h.getShort(14));
      int size = h.getInt(16), len = h.getInt(20);
      assertEquals(1, h.getShort(24));
      assertEquals(2, h.getShort(16 + size + 8));
      assertEquals(item.detailsXml(), new String(h.array(), 28, len, StandardCharsets.UTF_8));
   }

   @Test void theRecordingDateCanBeToday() throws Exception {
      File f = dir.resolve("x.ts").toFile();
      PushItem p = new PushItem(VideoInfo.fromName("Show - s01e01 - X 2006-07-17.mkv"), f, f, 60, true);
      assertTrue(p.detailsXml().contains("<startTime>2006-07-17T12:00:00Z</startTime>"));
      p.recordedNow();
      String xml = p.detailsXml();
      assertFalse(xml.contains("<startTime>2006"), xml);
      assertTrue(xml.contains("<startTime>" + java.time.Instant.now().minusSeconds(60).toString().substring(0, 10)), xml);
      assertTrue(xml.contains("<originalAirDate>2006-07-17T12:00:00Z</originalAirDate>"));
   }

   @Test void aShowFromBefore1970HasAValidRecordingDate() throws Exception {
      File f = dir.resolve("x.ts").toFile();
      PushItem p = new PushItem(VideoInfo.fromName("I Love Lucy - s01e01 - X 1951-10-15.mkv"), f, f, 60, true);
      String xml = p.itemXml("127.0.0.1", 1, 2);
      assertTrue(xml.contains("<CaptureDate>0x1FA40</CaptureDate>"), xml);
      assertTrue(p.detailsXml().contains("<originalAirDate>1951-10-15T12:00:00Z</originalAirDate>"));
   }

   @Test void closingEndsADownload() throws Exception {
      // Far more than the network buffers hold, and nobody reads it
      try (java.io.RandomAccessFile f = new java.io.RandomAccessFile(dir.resolve("x.ts").toFile(), "rw")) {
         f.setLength(188L * 1000000);
      }
      server.close();
      server = new PushServer(item, InetAddress.getByName("127.0.0.1"));
      server.startServers();
      try (Socket s = new Socket("127.0.0.1", server.getHttpPort())) {
         s.setSoTimeout(20000);
         s.getOutputStream().write(("GET /download/x.TiVo?id=" + item.id + " HTTP/1.1\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
         assertTrue(s.getInputStream().read() >= 0);
         server.close();
         long n = 0;
         byte[] b = new byte[1 << 16];
         try {
            for (int r; (r = s.getInputStream().read(b)) >= 0; )
               n += r;
         } catch (java.net.SocketException e) {
            // Reset
         }
         assertTrue(n < 188L * 1000000, "sent all of it");
         assertFalse(server.isFinished());
      }
   }

   @Test void movieAndShowNeverShareMadeUpIds() throws Exception {
      File f = dir.resolve("x.ts").toFile();
      VideoInfo movie = VideoInfo.fromName("Dune (2021).mkv"), show = VideoInfo.fromName("Dune - s01e01 - Dune.mkv");
      String[] m = new PushItem(movie, f, f, 0, true).ids(), s = new PushItem(show, f, f, 0, true).ids();
      assertTrue(VideoInfo.validIds(m[0], m[1]));
      assertTrue(VideoInfo.validIds(s[0], s[1]));
      assertNotEquals(m[0].substring(2), s[0].substring(2));
      assertTrue(new PushItem(movie, f, f, 0, true).detailsXml().contains("<showType value=\"8\">"));
   }
}
