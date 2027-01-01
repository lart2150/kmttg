package com.tivo.kmttg.main;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Stack;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.tivo.kmttg.task.tivopush;

/** How the job list treats pushes. Nothing is started. */
class PushJobTest {
   private Stack<jobData> before;

   @BeforeEach void setUp() {
      before = jobMonitor.JOBS;
      jobMonitor.JOBS = new Stack<jobData>();
   }

   @AfterEach void tearDown() {
      jobMonitor.JOBS = before;
   }

   private static jobData push(String tivo) {
      jobData job = new jobData();
      job.source = job.videoFile = "Show.mkv";
      job.tivoName = tivo;
      job.type = "tivopush";
      jobMonitor.submitNewJob(job);
      return job;
   }

   @Test void oneVideoCanGoToSeveralTivosButOnlyOnceToEach() {
      push("Bolt");
      push("Roamio");
      push("Bolt");
      push("Roamio");
      assertEquals(2, jobMonitor.JOBS.size());
      assertEquals("Roamio", jobMonitor.JOBS.get(1).tivoName);
   }

   @Test void closingKmttgKillsEveryJob() {
      push("Bolt");
      push("Roamio");
      push("Mini");
      jobMonitor.killRunning();
      assertTrue(jobMonitor.JOBS.isEmpty());
   }

   @Test void aPushDoesNotWaitForEncodingJobs() {
      assertFalse(jobMonitor.isActiveJob(push("Bolt")));
   }

   private static jobData running(String type, String tivo, String turn) throws Exception {
      jobData job = new jobData();
      job.type = type;
      job.tivoName = tivo;
      if (type.equals("tivopush")) {
         tivopush p = new tivopush(job);
         Field f = tivopush.class.getDeclaredField("turn");
         f.setAccessible(true);
         for (Object o : f.getType().getEnumConstants())
            if (o.toString().equals(turn))
               f.set(p, o);
         job.process = p;
      }
      return job;
   }

   @Test void aWaitingPushLeavesTheTivoToDownloads() throws Exception {
      assertFalse(jobMonitor.needsTivo(running("tivopush", "Bolt", "FREE")));
      assertTrue(jobMonitor.needsTivo(running("tivopush", "Bolt", "HELD")));
      assertTrue(jobMonitor.needsTivo(running("tivopush", "Bolt", "WANTED")), "no new download may start");
      assertTrue(jobMonitor.needsTivo(running("javadownload", "Bolt", null)));
      assertFalse(jobMonitor.needsTivo(running("encode", "Bolt", null)));
   }

   @Test void aPushGoesOnWhenTheDownloadIsDone() throws Exception {
      jobData push = running("tivopush", "Bolt", "WANTED"), download = running("javadownload", "Bolt", null);
      jobMonitor.giveTurns(Arrays.asList(push, download));
      assertTrue(((tivopush)push.process).wantsTurn());
      jobMonitor.giveTurns(Arrays.asList(push, running("javadownload", "Roamio", null), running("encode", "Bolt", null)));
      assertFalse(((tivopush)push.process).wantsTurn());
      assertTrue(jobMonitor.needsTivo(push));
   }

   @Test void onlyOneOfTwoWaitingPushesGoesOn() throws Exception {
      jobData a = running("tivopush", "Bolt", "WANTED"), b = running("tivopush", "Bolt", "WANTED"), c = running("tivopush", "Bolt", "FREE");
      jobMonitor.giveTurns(Arrays.asList(a, b, c));
      assertFalse(((tivopush)a.process).wantsTurn());
      assertTrue(((tivopush)b.process).wantsTurn());
   }
}
