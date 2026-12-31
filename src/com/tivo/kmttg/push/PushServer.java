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
import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.BindException;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.jmdns.JmDNS;
import javax.jmdns.ServiceInfo;
import javax.net.ServerSocketFactory;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

import com.tivo.kmttg.main.config;
import com.tivo.kmttg.util.debug;
import com.tivo.kmttg.util.log;

/**
 * Pretends to be a TiVo with one recording, for a real TiVo to copy: tells the
 * network about itself over mDNS, answers the questions over HTTPS and sends
 * the video over HTTP. Only talks to the TiVo it was made for.
 */
public class PushServer implements Closeable {
   private static final String SWVERSION = "21.11.1.v22-USC-11-849";
   private static final String NAME = "KMTTG";
   private static final String NS = "xmlns=\"http://www.tivo.com/developer/calypso-protocol-1.6/\"";
   private static final int BUS_PORT = 2191, HTTP_PORT = 9480, HTTPS_PORT = 9443;
   private static final Pattern RANGE = Pattern.compile("bytes=(\\d+)-(\\d*)");

   private final PushItem item;
   private final InetAddress target, local;
   private final String tsn;
   private final List<ServerSocket> sockets = new ArrayList<ServerSocket>();
   private final Set<Socket> connections = ConcurrentHashMap.newKeySet();
   private int httpPort, httpsPort;
   private JmDNS jmdns = null;
   private volatile boolean closed = false;
   // Tells the TiVos that we are gone, also when kmttg is closed during a copy
   private final Thread goodbye = new Thread(this::close, "push server goodbye");

   private volatile long position = 0;
   private volatile long lastActivity = System.currentTimeMillis();
   private volatile boolean started = false, finished = false;

   private interface Handler {
      void handle(Socket s) throws Exception;
   }

   public PushServer(PushItem item, InetAddress target) throws IOException {
      this.item = item;
      this.target = target;
      try (DatagramSocket s = new DatagramSocket()) {
         s.connect(target, 9);   // sends nothing, only picks the interface
         local = s.getLocalAddress();
      }
      tsn = makeTsn(config.MAK);
   }

   // Everyone on the network can see it, so it has only 16 bits of the hash: with
   // more of them, trying all 10 digit numbers would give the media access key away.
   static String makeTsn(String mak) throws IOException {
      try {
         byte[] hash = MessageDigest.getInstance("SHA-256").digest(mak.getBytes(StandardCharsets.UTF_8));
         return String.format("84900010000%02X%02X", hash[0], hash[1]);
      } catch (GeneralSecurityException e) {
         throw new IOException(e);
      }
   }

   /** The name and number the TiVo has to be given to find us. */
   public String getName() {
      return NAME;
   }

   public String getBodyId() {
      return "tsn:" + tsn;
   }

   public String getRecordingId() {
      return item.recordingId();
   }

   /** Bytes of the video sent so far. */
   public long getPosition() {
      return position;
   }

   public boolean isStarted() {
      return started;
   }

   /** True once the TiVo has had the last byte. */
   public boolean isFinished() {
      return finished;
   }

   public long idleMillis() {
      return System.currentTimeMillis() - lastActivity;
   }

   public void start() throws Exception {
      startServers();
      Runtime.getRuntime().addShutdownHook(goodbye);
      advertise();
   }

   // Without the mDNS part, for the tests
   void startServers() throws Exception {
      SSLContext tls = createTls();
      ServerSocketFactory plain = ServerSocketFactory.getDefault();
      ServerSocket https = open(tls.getServerSocketFactory(), HTTPS_PORT), http = open(plain, HTTP_PORT);
      httpsPort = https.getLocalPort();
      httpPort = http.getLocalPort();
      listen(https, this::http);
      listen(http, this::http);
      try {
         // The TiVo calls this port to look up the channel. Hanging up makes it go on at once.
         listen(new ServerSocket(BUS_PORT, 50, local), s -> {});
      } catch (IOException e) {
         log.warn("Port " + BUS_PORT + " is in use, so the TiVo will take 2 minutes to start the copy");
      }
   }

   // The same port every time if possible: a TiVo can remember the last one for an hour
   private ServerSocket open(ServerSocketFactory factory, int port) throws IOException {
      try {
         return factory.createServerSocket(port, 50, local);
      } catch (BindException e) {
         return factory.createServerSocket(0, 50, local);
      }
   }

   int getHttpPort() {
      return httpPort;
   }

   int getHttpsPort() {
      return httpsPort;
   }

   private void listen(ServerSocket server, Handler handler) {
      synchronized (sockets) {
         sockets.add(server);
      }
      thread(() -> {
         while (! closed) {
            final Socket s;
            try {
               s = server.accept();
            } catch (IOException e) {
               return;
            }
            thread(() -> {
               connections.add(s);
               try (Socket c = s) {
                  if (closed || ! c.getInetAddress().equals(target))
                     return;
                  c.setSoTimeout(90000);
                  handler.handle(c);
               } catch (Exception e) {
                  debug.print("push server: " + e);
               } finally {
                  connections.remove(s);
               }
            });
         }
      });
   }

   private static void thread(Runnable r) {
      Thread t = new Thread(r, "push server");
      t.setDaemon(true);
      t.start();
   }

   // Any certificate will do if it says serverAuth. Java can only make one with keytool.
   private SSLContext createTls() throws Exception {
      File dir = Files.createTempDirectory("kmttg-push").toFile(), store = new File(dir, "cert.p12"), out = new File(dir, "log.txt");
      String password = UUID.randomUUID().toString();
      try {
         String keytool = System.getProperty("java.home") + File.separator + "bin" + File.separator + "keytool";
         if (new File(keytool + ".exe").isFile())
            keytool += ".exe";
         Process p = new ProcessBuilder(keytool, "-genkeypair", "-alias", "push", "-keyalg", "RSA", "-keysize", "2048",
               "-startdate", "-2d", "-validity", "3650", "-dname", "CN=kmttg", "-ext", "eku=serverAuth",
               "-ext", "san=ip:" + local.getHostAddress(), "-storetype", "PKCS12", "-storepass", password,
               "-keystore", store.getPath()).redirectErrorStream(true).redirectOutput(out).start();
         if (! p.waitFor(60, TimeUnit.SECONDS)) {
            p.destroy();
            throw new IOException("keytool did not finish");
         }
         if (p.exitValue() != 0)
            throw new IOException("keytool failed: " + new String(Files.readAllBytes(out.toPath())).trim());
         KeyStore ks = KeyStore.getInstance("PKCS12");
         try (InputStream in = new FileInputStream(store)) {
            ks.load(in, password.toCharArray());
         }
         KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
         kmf.init(ks, password.toCharArray());
         SSLContext tls = SSLContext.getInstance("TLS");
         tls.init(kmf.getKeyManagers(), null, null);
         return tls;
      } finally {
         store.delete();
         out.delete();
         dir.delete();
      }
   }

   private void advertise() throws IOException {
      jmdns = JmDNS.create(local, NAME);
      Map<String,String> common = new HashMap<String,String>();
      common.put("TSN", tsn);
      common.put("platform", "tcd/Series6");
      common.put("swversion", SWVERSION);
      Map<String,String> videos = new HashMap<String,String>(common);
      videos.put("protocol", "https");
      videos.put("path", "/TiVoConnect?Command=QueryContainer&Container=%2FNowPlaying");
      Map<String,String> device = new HashMap<String,String>(common);
      device.put("path", "/");
      device.put("platformName", "TiVo Premiere");
      device.put("services", "_tivo-mindrpc._tcp,_tivo-remote._tcp");
      register("_tivo-device._tcp.local.", httpPort, device);
      register("_tivo-videos._tcp.local.", httpsPort, videos);
      register("_tivo-videostream._tcp.local.", httpsPort, videos);
   }

   private void register(String type, int port, Map<String,String> properties) throws IOException {
      jmdns.registerService(ServiceInfo.create(type, NAME, port, 0, 0, properties));
   }

   private void http(Socket s) throws Exception {
      InputStream in = new BufferedInputStream(s.getInputStream());
      OutputStream out = new BufferedOutputStream(s.getOutputStream(), 1 << 16);
      String request = readLine(in), range = null, line;
      while (! (line = readLine(in)).isEmpty()) {
         if (line.toLowerCase().startsWith("range:"))
            range = line.substring(6).trim();
      }
      lastActivity = System.currentTimeMillis();
      if (! request.contains("/download/"))
         log.print("TiVo asks: " + request.replaceAll("SerialNum=\\w+", "SerialNum=..."));
      else
         log.print("TiVo downloads" + (range == null ? "" : ", " + range));
      String[] r = request.split(" ");
      if (r.length < 2 || ! r[0].equals("GET")) {
         reply(out, 404, "text/plain", "not found");
         return;
      }
      int q = r[1].indexOf('?');
      String path = q < 0 ? r[1] : r[1].substring(0, q);
      Map<String,String> query = new HashMap<String,String>();
      for (String pair : (q < 0 ? "" : r[1].substring(q + 1)).split("&")) {
         int i = pair.indexOf('=');
         if (i > 0)
            query.put(pair.substring(0, i), URLDecoder.decode(pair.substring(i + 1), "UTF-8"));
      }
      String xml = "<?xml version=\"1.0\" encoding=\"utf-8\"?>", command = query.getOrDefault("Command", "");
      boolean ours = ("" + item.id).equals(query.get("id"));
      if (path.equals("/TiVoConnect") && command.equals("QueryFormats")) {
         reply(out, 200, "text/xml", xml + "<TiVoFormats " + NS + "><Format><ContentType>" + PushItem.PS
            + "</ContentType><Description/></Format></TiVoFormats>");
      } else if (path.equals("/TiVoConnect") && command.equals("QueryItem") && query.getOrDefault("Url", "").endsWith("." + item.id)) {
         reply(out, 200, "text/xml", xml + "<TiVoItem " + NS + ">" + itemXml() + "</TiVoItem>");
      } else if (path.equals("/TiVoConnect") && command.equals("QueryContainer")) {
         reply(out, 200, "text/xml", xml + "<TiVoContainer " + NS + "><Details><Title>Now Playing</Title>"
            + "<ContentType>x-tivo-container/tivo-videos</ContentType><SourceFormat>x-tivo-container/tivo-dvr</SourceFormat>"
            + "<TotalItems>1</TotalItems></Details><ItemStart>0</ItemStart><ItemCount>1</ItemCount>" + itemXml() + "</TiVoContainer>");
      } else if (path.equals("/TiVoVideoDetails") && ours) {
         reply(out, 200, "text/xml", item.detailsXml());
      } else if (path.startsWith("/download/") && ours) {
         download(out, range);
      } else {
         reply(out, 404, "text/plain", "not found");
      }
   }

   private String itemXml() throws IOException {
      return item.itemXml(local.getHostAddress(), httpPort, httpsPort);
   }

   private static String readLine(InputStream in) throws IOException {
      StringBuilder b = new StringBuilder();
      int c;
      while ((c = in.read()) >= 0 && c != '\n') {
         if (c != '\r')
            b.append((char)c);
         if (b.length() > 16384)
            throw new IOException("request too long");
      }
      if (c < 0 && b.length() == 0)
         throw new IOException("connection closed");
      return b.toString();
   }

   private static void reply(OutputStream out, int code, String type, String body) throws IOException {
      byte[] b = body.getBytes(StandardCharsets.UTF_8);
      headers(out, code, type, b.length, "");
      out.write(b);
      out.flush();
   }

   private static void headers(OutputStream out, int code, String type, long length, String more) throws IOException {
      String text = code == 200 ? "OK" : code == 206 ? "Partial Content" : code == 416 ? "Range Not Satisfiable" : "Not Found";
      out.write(("HTTP/1.1 " + code + " " + text + "\r\nServer: tivo-httpd-1:" + SWVERSION + "\r\nContent-Type: " + type
         + "\r\nContent-Length: " + length + "\r\n" + more + "Connection: close\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
   }

   private void download(OutputStream out, String range) throws IOException {
      Matcher m = RANGE.matcher(range == null ? "" : range);
      boolean partial = m.matches();
      long from = partial ? Long.parseLong(m.group(1)) : 0;
      // A TiVo that resumes counts from the start of the video, without the header
      byte[] head = from > 0 ? new byte[0] : item.head();
      long total = head.length + item.videoSize(), last = total - 1;
      if (partial && ! m.group(2).isEmpty())
         last = Math.min(last, Long.parseLong(m.group(2)));
      if (from > last) {
         headers(out, 416, "text/plain", 0, "Content-Range: bytes */" + total + "\r\n");
         out.flush();
         return;
      }
      started = true;
      // This type says that a .TiVo header comes first; the one ending in -ts does not
      headers(out, partial ? 206 : 200, PushItem.PS, last - from + 1,
         partial ? "Content-Range: bytes " + from + "-" + last + "/" + total + "\r\n" : "");
      int n = (int)Math.min(head.length, last - from + 1);
      out.write(head, 0, n);
      position = from;
      int bad = item.sendVideo(out, from, last - from + 1 - n, sent -> {
         position += sent;
         lastActivity = System.currentTimeMillis();
      });
      out.flush();
      if (bad > 0)
         log.warn("Replaced " + bad + " damaged packets in the video");
      if (last == total - 1)
         finished = true;
   }

   @Override
   public synchronized void close() {
      if (closed)
         return;
      closed = true;
      try {
         Runtime.getRuntime().removeShutdownHook(goodbye);
      } catch (IllegalStateException e) {
         // This is the shutdown
      }
      synchronized (sockets) {
         for (ServerSocket s : sockets) {
            try {
               s.close();
            } catch (IOException e) {
               debug.print("push server close: " + e);
            }
         }
         sockets.clear();
      }
      // A download would go on to the end otherwise
      for (Socket s : connections) {
         try {
            s.close();
         } catch (IOException e) {
            debug.print("push server close: " + e);
         }
      }
      if (jmdns != null) {
         // Says goodbye, so the TiVos forget us at once
         jmdns.unregisterAllServices();
         try {
            jmdns.close();
         } catch (IOException e) {
            debug.print("push server close: " + e);
         }
         jmdns = null;
      }
   }
}
