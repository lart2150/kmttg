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
package com.tivo.kmttg.task;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Serializable;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;

import com.tivo.kmttg.JSON.JSONArray;
import com.tivo.kmttg.JSON.JSONException;
import com.tivo.kmttg.JSON.JSONObject;
import com.tivo.kmttg.gui.swing.SwingUtil;
import com.tivo.kmttg.main.config;
import com.tivo.kmttg.main.jobData;
import com.tivo.kmttg.main.jobMonitor;
import com.tivo.kmttg.main.kmttg;
import com.tivo.kmttg.push.Encoder;
import com.tivo.kmttg.push.MediaPlan;
import com.tivo.kmttg.push.PushItem;
import com.tivo.kmttg.push.PushServer;
import com.tivo.kmttg.push.Transcode;
import com.tivo.kmttg.rpc.Remote;
import com.tivo.kmttg.util.backgroundProcess;
import com.tivo.kmttg.util.debug;
import com.tivo.kmttg.util.log;

/**
 * Copy a video file to a TiVo. kmttg acts as a TiVo that has the video as a
 * recording and tells the real one to copy it. Uses job.videoFile,
 * job.tivoName (the one to copy to), job.pushInfo, job.pushKeepHevc,
 * job.pushEncoder and job.pushQuality.
 */
public class tivopush extends baseTask implements Serializable {
   private static final long serialVersionUID = 1L;
   // The server needs a fixed port, so two pushes at once would be in each other's way
   private static final ReentrantLock ONE_AT_A_TIME = new ReentrantLock();   // kmttg makes one copy at a time
   /**
    * Whether this job has the TiVo for itself, as only one transfer at a time is
    * allowed. It starts with it, but leaves it to downloads while it only waits.
    * WANTED keeps new ones from starting, until the last one is done.
    */
   enum Turn { HELD, FREE, WANTED }
   volatile Turn turn = Turn.HELD;
   private static final int FIND_SECONDS = 10;    // for the TiVo to notice us
   private static final int ANSWER_SECONDS = 300; // it needs 2 minutes if it cannot reach port 2191
   private static final int IDLE_SECONDS = 180;   // it retries a broken copy every 30 s or so

   private transient Thread thread = null;
   private transient volatile Transcode transcode = null;
   private transient volatile Process examining = null;
   private transient volatile Remote remote = null;
   private transient volatile PushServer server = null;
   private volatile boolean running = false, killed = false, success = false;
   private volatile String status = "running";
   private volatile int percent = 0;
   private volatile boolean measuring = false;
   private final jobData job;

   public tivopush(jobData job) {
      debug.print("job=" + job);
      this.job = job;
   }

   public backgroundProcess getProcess() {
      return null;
   }

   public Boolean launchJob() {
      debug.print("");
      if (start()) {
         job.process = this;
         jobMonitor.updateJobStatus(job, "running");
         job.time = new Date().getTime();
         return true;
      }
      return false;
   }

   public Boolean start() {
      debug.print("");
      if (! new File(job.videoFile).isFile()) {
         log.error("File not found: " + job.videoFile);
         return false;
      }
      log.print(">> COPYING TO '" + job.tivoName + "': " + job.videoFile + " ...");
      running = true;
      thread = new Thread(new Runnable() {
         @Override public void run() {
            try {
               push();
               success = true;
            } catch (InterruptedException e) {
               // Killed
            } catch (Exception e) {
               if (! killed)
                  log.error("Copy to '" + job.tivoName + "' failed: " + (e.getMessage() == null ? e.toString() : e.getMessage()));
            } finally {
               running = false;
            }
         }
      }, "tivopush");
      thread.setDaemon(true);
      thread.start();
      return true;
   }

   public void kill() {
      debug.print("");
      log.warn("Killing '" + job.type + "' file: " + job.videoFile);
      killed = true;
      if (thread != null)
         thread.interrupt();
      // None of these notice an interrupt
      Transcode t = transcode;
      if (t != null)
         t.stop();
      Process p = examining;
      if (p != null)
         p.destroy();
      Remote r = remote;
      if (r != null)
         r.disconnect();
      // The thread closes the server. That takes some seconds, which the window should not wait for.
      PushServer s = server;
      if (s != null && kmttg._shuttingDown)
         s.close();
      if (kmttg._shuttingDown && thread != null) {
         // Time to tell the TiVo
         try {
            thread.join(8000);
         } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
         }
      }
   }

   // Returns true if still running, false if job finished
   public Boolean check() {
      if (running) {
         Transcode t = transcode;
         if (measuring && t != null)
            status = "measuring " + t.getPercent() + "%";
         if (config.GUIMODE) {
            config.gui.jobTab_UpdateJobMonitorRowStatus(job, jobMonitor.getElapsedTime(job.time) + "---" + status);
            if (jobMonitor.isFirstJobInMonitor(job))
               progress(percent, String.format("push: %d%% %s", percent, config.kmttg));
         }
         return true;
      }
      if (config.GUIMODE && jobMonitor.isFirstJobInMonitor(job))
         progress(0, config.kmttg);
      jobMonitor.removeFromJobList(job);
      if (success) {
         log.warn("tivopush job completed: " + jobMonitor.getElapsedTime(job.time));
         log.print("---DONE--- job=" + job.type + " file=" + job.videoFile + " TiVo=" + job.tivoName);
      }
      return false;
   }

   private static void progress(final int value, final String title) {
      SwingUtil.runLater(new Runnable() {
         @Override public void run() {
            config.gui.setTitle(title);
            config.gui.progressBar_setValue(value);
         }
      });
   }

   private void push() throws Exception {
      File source = new File(job.videoFile);
      PushItem item;
      if (PushItem.isTivoFile(source)) {
         item = new PushItem(job.pushInfo, source, source, 0, true);
      } else {
         MediaPlan plan = examine(source);
         // Without one there is no bitrate either, which decides whether it is converted
         boolean measured = plan.duration <= 0;
         if (measured)
            findDuration(plan, source);
         if (! job.pushKeepHevc && plan.isHevc())
            log.warn("Converting HEVC video, as a TiVo Mini cannot play it");
         else if (! job.pushKeepHevc && plan.isTooFastForMini())
            log.warn("Converting video of more than 30 Mbit/s, as it stutters on a TiVo Mini");
         List<String> fallback = null;
         long limit = 0;
         if (! plan.copiesVideo(job.pushKeepHevc)) {
            if (! measured)
               findDuration(plan, source);
            limit = plan.sizeLimit(job.pushKeepHevc, job.pushEncoder, job.pushQuality);
            if (! job.pushEncoder.isSoftware())
               fallback = plan.command(config.ffmpeg, source, job.pushKeepHevc, job.pushEncoder.software(), job.pushQuality);
            log.warn(String.format("The video has to be converted. The copy will take %.2f GB.", limit / Math.pow(2, 30)));
         }
         List<String> command = plan.command(config.ffmpeg, source, job.pushKeepHevc, job.pushEncoder, job.pushQuality);
         log.print(String.join(" ", command));
         transcode = new Transcode(command, plan.duration, limit, fallback);
         if (transcode.getSize() == 0) {
            status = "measuring";
            measuring = true;
            try {
               transcode.measure();
            } catch (IOException e) {
               if (killed)
                  throw new InterruptedException();
               throw e;
            } finally {
               measuring = false;
            }
         }
         item = new PushItem(job.pushInfo, source, transcode, plan.duration, plan.height >= 720);
      }
      if (config.push_date_today)
         item.recordedNow();
      while (true) {
         // Not while holding the lock: a recording can take hours, and other TiVos are free
         waitForRecordings();
         status = "waiting for another copy";
         while (ONE_AT_A_TIME.isLocked()) {
            turn = Turn.FREE;
            Thread.sleep(500);
         }
         takeTurn();
         if (! ONE_AT_A_TIME.tryLock())
            continue;
         try {
            if (killed)
               throw new InterruptedException();
            if (send(item))
               return;
         } finally {
            ONE_AT_A_TIME.unlock();
         }
      }
   }

   private void takeTurn() throws InterruptedException {
      if (turn == Turn.HELD)
         return;
      status = "waiting for a download from this TiVo";
      turn = Turn.WANTED;
      while (turn != Turn.HELD)
         Thread.sleep(200);
   }

   /** False while it only waits, so a download from the same TiVo can run. */
   public boolean needsTivo() {
      return turn != Turn.FREE;
   }

   /** True if it can go on once nothing else uses the TiVo. */
   public boolean wantsTurn() {
      return turn == Turn.WANTED;
   }

   /** Only for jobMonitor, which also starts the downloads: that way they cannot get in between. */
   public void giveTurn() {
      turn = Turn.HELD;
   }

   private MediaPlan examine(File source) throws Exception {
      status = "examining";
      List<String> lines = new ArrayList<String>();
      Process p = new ProcessBuilder(config.ffmpeg, "-hide_banner", "-i", source.getPath()).redirectErrorStream(true).start();
      p.getOutputStream().close();
      try (BufferedReader in = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
         String line;
         while ((line = in.readLine()) != null && lines.size() < 5000)
            lines.add(line);
      } finally {
         p.destroy();
      }
      MediaPlan plan = MediaPlan.parse(lines);
      if (! plan.hasVideo())
         throw new IOException("no video found in " + source);
      return plan;
   }

   // The size that the TiVo is told depends on it, so what the file says about itself is not good enough
   private void findDuration(MediaPlan plan, File source) throws Exception {
      Process p = new ProcessBuilder(plan.packetCommand(config.ffmpeg, source)).redirectError(ProcessBuilder.Redirect.DISCARD).start();
      examining = p;
      double seconds = 0;
      try (BufferedReader in = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
         if (killed)
            throw new InterruptedException();
         p.getOutputStream().close();
         String line;
         while ((line = in.readLine()) != null) {
            seconds = Math.max(seconds, plan.addPacket(line));
            status = plan.duration > 0 ? "measuring " + (int)Math.min(100, seconds * 100 / plan.duration) + "%" : "measuring";
         }
      } catch (IOException e) {
         if (! killed)
            throw e;
      } finally {
         examining = null;
         p.destroy();
      }
      if (killed)
         throw new InterruptedException();
      if (seconds <= 0)
         throw new IOException("cannot find out how long the video is");
      if (plan.duration > 0 && Math.abs(seconds - plan.duration) > 5)
         log.warn(String.format("The video is %.0f s long, not %.0f s as the file says. It may be damaged or unfinished.", seconds, plan.duration));
      plan.setDuration(seconds, source.length());
   }

   // False if a recording has started in the meantime
   private boolean send(PushItem item) throws Exception {
      status = "contacting " + job.tivoName;
      Remote r = new Remote(job.tivoName);
      remote = r;
      PushServer s = null;
      String recordingId = null;
      boolean complete = false;
      try {
         if (! r.success)
            throw new IOException("no RPC connection to the TiVo");
         if (isRecording(r))
            return false;
         s = new PushServer(item, InetAddress.getByName(Remote.getIPForTivo(job.tivoName)));
         server = s;
         s.start();
         Thread.sleep(FIND_SECONDS * 1000);

         JSONObject json = new JSONObject();
         json.put("bodyId", r.bodyId_get());
         json.put("recordingId", s.getRecordingId());
         json.put("remoteHostBodyId", s.getBodyId());
         json.put("remoteHostUniqueName", s.getName());
         json.put("ignoreConflicts", true);
         // Has to stay connected for the answer, or the TiVo drops the copy without a word
         JSONObject reply = r.commandWithErrors("recordingTransfer", json, ANSWER_SECONDS);
         if (reply != null && reply.has("recording"))
            recordingId = reply.getJSONObject("recording").getString("recordingId");
         if (killed)
            throw new InterruptedException();
         if (reply == null)
            throw new IOException("the TiVo did not answer");
         if (recordingId == null)
            throw new IOException("the TiVo refused it: " + reason(reply));
         follow(s, item, recordingId);
         complete = true;
         return true;
      } finally {
         r = remote;   // follow can have made a new one
         remote = null;
         server = null;
         if (s != null)
            s.close();
         if (transcode != null)
            transcode.stop();
         r.disconnect();
         if (recordingId != null && ! complete)
            removePartial(recordingId);
      }
   }

   // Without this the TiVo goes on trying for minutes. All that time the copy counts as a recording in progress.
   private void removePartial(String recordingId) {
      Thread.interrupted();   // a kill would break the connection
      try {
         Remote r = new Remote(job.tivoName);
         if (! r.success)
            throw new IOException("no RPC connection");
         try {
            // Not if it got done after all
            if (! state(r, recordingId).equals("inProgress"))
               return;
            JSONObject json = new JSONObject();
            json.put("recordingId", new JSONArray().put(recordingId));
            if (r.Command("Delete", json) == null)
               throw new IOException("it refused");
            log.warn("Removed the unfinished copy from '" + job.tivoName + "'");
         } finally {
            r.disconnect();
         }
      } catch (Exception e) {
         log.error("Could not remove the unfinished copy from '" + job.tivoName + "': " + e.getMessage());
      }
   }

   static String reason(JSONObject reply) {
      String reason = reply.optString("reason", reply.optString("text", ""));
      if (reason.equals("sourceNotFound"))
         return "it cannot find kmttg on the network. Check that the firewall lets Java accept connections.";
      return reason.isEmpty() ? reply.toString() : reason;
   }

   private void waitForRecordings() throws Exception {
      status = "contacting " + job.tivoName;
      Remote r = new Remote(job.tivoName);
      remote = r;
      try {
         if (killed)
            throw new InterruptedException();
         if (! r.success)
            throw new IOException("no RPC connection to the TiVo");
         for (boolean told = false; isRecording(r); told = true) {
            if (! told)
               log.warn("'" + job.tivoName + "' is recording: the copy starts when that is done");
            status = "waiting for a recording to end";
            turn = Turn.FREE;
            Thread.sleep(60000);
         }
      } finally {
         remote = null;
         r.disconnect();
      }
   }

   private static boolean isRecording(Remote r) throws Exception {
      JSONObject json = new JSONObject();
      json.put("bodyId", r.bodyId_get());
      json.put("state", new JSONArray("[\"inProgress\"]"));
      json.put("levelOfDetail", "low");
      JSONObject reply = r.Command("recordingSearch", json);
      if (reply == null)
         throw new IOException("the TiVo does not say whether it is recording");
      return reply.has("recording");
   }

   private void follow(PushServer s, PushItem item, String recordingId) throws Exception {
      long begin = System.currentTimeMillis(), asked = 0, connected = 0;
      while (true) {
         Thread.sleep(1000);
         if (killed)
            throw new InterruptedException();
         long sent = s.getPosition(), now = System.currentTimeMillis();
         percent = (int)(sent * 100 / Math.max(1, item.videoSize()));
         status = String.format("%d%%---%.2f MB---%s", percent, sent / Math.pow(2, 20), jobMonitor.getRate(sent, begin));
         if (transcode != null && transcode.getError() != null)
            throw new IOException("ffmpeg could not convert the file: " + transcode.getError());
         if ((s.isFinished() || s.idleMillis() > 30000) && now - asked > 3000) {
            asked = now;
            String state = state(remote, recordingId);
            if (state.isEmpty() && ! killed && now - connected > 30000) {
               // The connection has been idle during the whole copy, so it can be gone
               connected = now;
               remote.disconnect();
               remote = new Remote(job.tivoName);
               state = state(remote, recordingId);
            }
            if (state.equals("complete") && s.isFinished())
               return;
            if (s.isFinished() && state.equals("deleted"))
               throw new IOException("the TiVo removed the copy at the end");
         }
         if (s.idleMillis() > IDLE_SECONDS * 1000)
            throw new IOException(s.isFinished() ? "the TiVo has everything but did not finish the recording"
               : "the TiVo stopped at " + percent + "%");
      }
   }

   private static String state(Remote r, String recordingId) throws JSONException {
      JSONObject json = new JSONObject();
      json.put("recordingId", recordingId);
      JSONObject reply = r.Command("Search", json);
      if (reply == null)
         return "";
      if (! reply.has("recording"))
         return "deleted";
      return reply.getJSONArray("recording").getJSONObject(0).optString("state");
   }
}
