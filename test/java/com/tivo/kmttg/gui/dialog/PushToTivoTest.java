package com.tivo.kmttg.gui.dialog;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.awt.Component;
import java.awt.Container;
import java.awt.GraphicsEnvironment;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JList;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.tivo.kmttg.gui.swing.SwingTest;
import com.tivo.kmttg.main.config;
import com.tivo.kmttg.push.Compatibility;
import com.tivo.kmttg.push.Encoder;
import com.tivo.kmttg.push.IdSearch;
import com.tivo.kmttg.push.VideoInfo;

/** What the dialog offers and what the user's choice means. Never contacts a TiVo. */
class PushToTivoTest {
   @TempDir Path dir;
   private SwingTest.State state;
   private JDialog dialog;

   @BeforeEach void setUp() {
      assumeFalse(GraphicsEnvironment.isHeadless(), "needs a display");
      state = new SwingTest.State();
   }

   @AfterEach void tearDown() throws Exception {
      if (state == null)
         return;
      SwingTest.run(() -> {
         if (dialog != null)
            dialog.dispose();
      });
      state.restore();
   }

   private static <T extends Component> T find(Container c, Class<T> type, String text) {
      for (Component k : c.getComponents()) {
         if (type.isInstance(k) && (text == null || k instanceof AbstractButton && ((AbstractButton)k).getText().contains(text)
               || k instanceof JComboBox && ("" + ((JComboBox<?>)k).getSelectedItem()).contains(text)))
            return type.cast(k);
         if (k instanceof Container) {
            T t = find((Container)k, type, text);
            if (t != null)
               return t;
         }
      }
      return null;
   }

   private static IdSearch.Program program(String ct, int episode, String title, String date) {
      IdSearch.Program p = new IdSearch.Program();
      p.parent = new IdSearch.Title();
      p.parent.title = "Father Brown";
      p.parent.description = "A Catholic priest has a gift for solving mysteries in his English village. ".repeat(5);
      p.contentId = "tivo:ct." + ct;
      p.seriesId = "SH0265039095";
      p.programId = "EP0265039095-" + ct;
      p.season = 8;
      p.episode = episode;
      p.episodeTitle = title;
      p.airDate = date;
      p.isEpisode = true;
      return p;
   }

   @Test void theUserPicksTheEpisode() throws Exception {
      SwingTest.run(() -> {
         pushToTivo d = new pushToTivo(dir.resolve("Father Brown - s08e09 - Something 2020-01-16.mkv").toFile(), Arrays.asList("Bolt"));
         dialog = d.create(null);
         JButton push = find(dialog.getContentPane(), JButton.class, "Push");
         assertFalse(push.isEnabled());
         IdSearch.Result r = new IdSearch.Result();
         r.programs.add(program("0422721386", 9, "The Fall of the House of St Gardner", "2020-01-16"));
         r.programs.add(program("0422721387", 10, "The Tower of Lost Souls", "2020-01-17"));
         r.titles.add(r.programs.get(0).parent);
         d.showResult(r);
         assertFalse(push.isEnabled(), "nothing certain, so the user has to choose");
         JList<?> list = find(dialog.getContentPane(), JList.class, null);
         assertEquals(3, list.getModel().getSize());
         list.setSelectedIndex(1);
         assertTrue(push.isEnabled());
         assertEquals("EP0265039095-0422721387", d.chosen().programId);
         assertEquals(10, d.chosen().episode);
         r.clear = r.programs.get(0);
         d.showResult(r);
         assertEquals("EP0265039095-0422721386", d.chosen().programId);
         list.setSelectedIndex(2);
         assertFalse(d.chosen().hasIds());
         assertTrue(dialog.getWidth() < 1000, "a long description made it " + dialog.getWidth() + " wide");
         list.setSelectedIndex(0);
         String shot = System.getProperty("pushToTivo.screenshot");
         if (shot != null) {
            BufferedImage i = new BufferedImage(dialog.getContentPane().getWidth(), dialog.getContentPane().getHeight(), BufferedImage.TYPE_INT_RGB);
            dialog.getContentPane().printAll(i.getGraphics());
            javax.imageio.ImageIO.write(i, "png", new File(shot));
         }
      });
   }

   @Test void hevcIsOnlyOfferedIfTheTivosPlayIt() throws Exception {
      Encoder before = config.push_encoder;
      Compatibility target = config.push_compatibility;
      try {
         SwingTest.run(() -> {
            config.push_encoder = Encoder.AMF_HEVC;
            config.push_compatibility = Compatibility.MINI;
            pushToTivo d = new pushToTivo(dir.resolve("Father Brown - s08e09 - X 2020-01-16.mkv").toFile(), Arrays.asList("Bolt"));
            dialog = d.create(null);
            JComboBox<?> compatibility = find(dialog.getContentPane(), JComboBox.class, "Mini");
            assertSame(Compatibility.MINI, compatibility.getSelectedItem());
            JComboBox<?> list = find(dialog.getContentPane(), JComboBox.class, "H.264");
            assertSame(Encoder.AMF_H264, list.getSelectedItem(), "the same make as last time, but for a Mini too");
            d.showEncoders(Arrays.asList(Encoder.X264, Encoder.AMF_H264, Encoder.X265, Encoder.AMF_HEVC));
            assertEquals(2, list.getItemCount());
            assertSame(Encoder.AMF_H264, list.getSelectedItem());
            compatibility.setSelectedItem(Compatibility.BOLT);
            assertEquals(4, list.getItemCount());
            assertSame(Encoder.AMF_HEVC, list.getSelectedItem());
            list.setSelectedItem(Encoder.X265);
            compatibility.setSelectedItem(Compatibility.MINI);
            assertEquals(2, list.getItemCount());
            assertSame(Encoder.X264, list.getSelectedItem());
            d.showEncoders(Arrays.asList(Encoder.X264));
            assertSame(Encoder.X264, list.getSelectedItem());
         });
      } finally {
         config.push_encoder = before;
         config.push_compatibility = target;
      }
   }

   @Test void linesThatReadTheSameShowTheirDescription() throws Exception {
      SwingTest.run(() -> {
         pushToTivo d = new pushToTivo(dir.resolve("The Closer - s02e06 - Out of Focus.mkv").toFile(), Arrays.asList("Bolt"));
         dialog = d.create(null);
         IdSearch.Result r = new IdSearch.Result();
         IdSearch.Program a = program("1", 6, "Out of Focus", "2006-07-17"), b = program("2", 6, "Out of Focus", "2006-07-17"),
            c = program("3", 7, "Head Over Heels", "2006-07-24");
         a.description = "When a paparazzo";
         b.description = "Brenda investiga";
         r.programs.addAll(Arrays.asList(a, b, c));
         d.showResult(r);
         assertTrue(d.line(a).endsWith(": When a paparazzo"));
         assertTrue(d.line(b).endsWith(": Brenda investiga"));
         assertEquals(pushToTivo.describe(c), d.line(c));
      });
   }

   @Test void metadataFileIsOfferedFirst() throws Exception {
      File video = dir.resolve("Father Brown - s08e09 - X 2020-01-16.mp4").toFile();
      Files.writeString(new File(video.getPath() + ".txt").toPath(), "title : Father Brown\r\nepisodeTitle : The Fall\r\n"
         + "seriesId : SH0265039095\r\nprogramId : EP0265039095-0422721386\r\n");
      SwingTest.run(() -> {
         pushToTivo d = new pushToTivo(video, Arrays.asList("Bolt"));
         dialog = d.create(null);
         d.showResult(new IdSearch.Result());
         JList<?> list = find(dialog.getContentPane(), JList.class, null);
         assertTrue(list.getModel().getElementAt(0).toString().contains("[from "));
         list.setSelectedIndex(0);
         VideoInfo v = d.chosen();
         assertEquals("EP0265039095-0422721386", v.programId);
         assertEquals("The Fall", v.episodeTitle);
      });
   }
}
