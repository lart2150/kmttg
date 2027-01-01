package com.tivo.kmttg.gui.dialog;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.awt.GraphicsEnvironment;
import java.util.Arrays;

import org.junit.jupiter.api.Test;

import com.tivo.kmttg.gui.swing.SwingTest;
import com.tivo.kmttg.main.config;
import com.tivo.kmttg.push.Compatibility;
import com.tivo.kmttg.push.Encoder;

class PushSettingsTest {
   @Test void keepsWhatWasChosen() throws Exception {
      assumeFalse(GraphicsEnvironment.isHeadless(), "needs a display");
      Compatibility compatibility = config.push_compatibility;
      Encoder encoder = config.push_encoder;
      int quality = config.push_quality;
      boolean today = config.push_date_today;
      try {
         SwingTest.run(() -> {
            pushSettings p = new pushSettings();
            config.push_compatibility = Compatibility.BOLT;
            config.push_encoder = Encoder.AMF_HEVC;
            config.push_quality = 17;
            config.push_date_today = true;
            p.load();
            // Not among the ones that work with this ffmpeg, but still the user's choice
            p.show("2.8 (2016)", Arrays.asList(Encoder.X264, Encoder.X265));
            config.push_compatibility = Compatibility.MINI;
            config.push_encoder = Encoder.X264;
            config.push_quality = 20;
            config.push_date_today = false;
            p.save();
            assertSame(Compatibility.BOLT, config.push_compatibility);
            assertSame(Encoder.AMF_HEVC, config.push_encoder);
            assertEquals(17, config.push_quality);
            assertTrue(config.push_date_today);
         });
      } finally {
         config.push_compatibility = compatibility;
         config.push_encoder = encoder;
         config.push_quality = quality;
         config.push_date_today = today;
      }
   }
}
