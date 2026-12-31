package com.tivo.kmttg.main;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Stack;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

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

   @Test void aPushDoesNotWaitForEncodingJobs() {
      assertFalse(jobMonitor.isActiveJob(push("Bolt")));
   }
}
