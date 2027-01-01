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
package com.tivo.kmttg.gui.dialog;

import java.awt.Color;
import java.io.File;
import java.util.ArrayList;
import java.util.List;

import javax.swing.DefaultComboBoxModel;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.SpinnerNumberModel;

import com.tivo.kmttg.gui.swing.SwingUtil;
import com.tivo.kmttg.main.config;
import com.tivo.kmttg.push.Compatibility;
import com.tivo.kmttg.push.Encoder;
import com.tivo.kmttg.push.EncoderCheck;

import net.miginfocom.swing.MigLayout;

/** The "Push to TiVo" tab of the configuration. */
class pushSettings extends JPanel {
   private static final long serialVersionUID = 1L;
   static final String COMPATIBILITY_TIP = "<html>Where the video will be watched. What these TiVos cannot play is converted, other video is copied as it is.<br>"
      + "A Mini plays the recordings of its Bolt, but not HEVC (H.265), nor video of more than 30 Mbit/s.<br>"
      + "The limits of the Roamio and the Premiere come from their software, nobody has tested them yet.<br>"
      + "Other kinds of TiVo are unknown. The first choice is the safest for them.</html>";
   static final String AIR_DATE = "Original air date", TODAY = "Today";

   private final JComboBox<Compatibility> compatibility = new JComboBox<Compatibility>(Compatibility.values());
   private final JComboBox<Encoder> encoder = new JComboBox<Encoder>();
   private final JSpinner quality = new JSpinner(new SpinnerNumberModel(Encoder.DEFAULT_QUALITY, Encoder.BEST, Encoder.WORST, 1));
   private final JComboBox<String> date = new JComboBox<String>(new String[] {AIR_DATE, TODAY});
   private final JLabel version = new JLabel(" "), captions = new JLabel(" "), warning = new JLabel(" ");
   private volatile String checking = null;

   pushSettings() {
      super(new MigLayout("gapx 5, gapy 5, wrap 2"));
      add(new JLabel("Compatibility"));
      add(compatibility);
      compatibility.setToolTipText(COMPATIBILITY_TIP);
      warning.setForeground(Color.RED);
      add(warning, "skip 1");
      compatibility.addActionListener(e -> warning.setText(warning((Compatibility)compatibility.getSelectedItem())));
      add(new JLabel("Convert with"));
      add(encoder);
      encoder.setPrototypeDisplayValue(Encoder.NVENC_HEVC);   // the longest
      encoder.setToolTipText("<html>Only for video that the chosen TiVos cannot play. Other video is copied as it is.<br>"
         + "The list has what works on this computer. H.265 is only used if the<br>"
         + "<b>Compatibility</b> allows it, as a Mini cannot play it.</html>");
      encoder.addActionListener(e -> captions());
      add(captions, "skip 1");
      add(new JLabel("Quality"));
      add(quality);
      quality.setToolTipText("Constant quality, like CRF: " + Encoder.BEST + " is the best, " + Encoder.WORST + " the smallest");
      add(new JLabel("Recording date"));
      add(date);
      date.setToolTipText("<html>Decides the place in My Shows. With the air date an old show ends up far down in the list.<br>"
         + "The show's details have the real air date either way.</html>");
      add(new JLabel("ffmpeg"), "gaptop 15");
      add(version, "gaptop 15");
      add(new JLabel("<html>Closed captions: video that is copied as it is keeps them, and so do the CPU encoders.<br>"
         + "AMD loses them. NVIDIA and Intel should keep them, but that is not tested.<br><br>"
         + "The ffmpeg that comes with kmttg is from 2016. It has no AMD or NVIDIA encoders, and loses<br>"
         + "captions with H.265. For those, set a newer one in the Programs tab. Version 8.1 is tested.</html>"), "skip 1");
      fill(null);
   }

   static String warning(Compatibility c) {
      return c == Compatibility.EVERYTHING ? Compatibility.WARNING : " ";
   }

   void load() {
      compatibility.setSelectedItem(config.push_compatibility);
      select(config.push_encoder);
      quality.setValue(Math.max(Encoder.BEST, Math.min(Encoder.WORST, config.push_quality)));
      date.setSelectedItem(config.push_date_today ? TODAY : AIR_DATE);
   }

   void save() {
      config.push_compatibility = (Compatibility)compatibility.getSelectedItem();
      config.push_encoder = (Encoder)encoder.getSelectedItem();
      config.push_quality = (Integer)quality.getValue();
      config.push_date_today = TODAY.equals(date.getSelectedItem());
   }

   /** Finds out in the background what this ffmpeg can do. */
   void check(String ffmpeg) {
      // Another version can have been put in the same place
      String key = ffmpeg + "|" + new File(ffmpeg).lastModified();
      if (key.equals(checking))
         return;
      checking = key;
      version.setText("Checking which encoders work...");
      new Thread(() -> {
         String v = EncoderCheck.version(ffmpeg);
         List<Encoder> found = EncoderCheck.available(ffmpeg);
         SwingUtil.runLater(() -> {
            if (key.equals(checking))
               show(v, found);
         });
      }, "push settings encoders").start();
   }

   void show(String v, List<Encoder> found) {
      version.setText(v == null ? "Not found. Set it in the Programs tab." : v);
      fill(found);
   }

   // Keeps what was chosen, also if it does not work with this ffmpeg: a push then takes another one
   private void fill(List<Encoder> found) {
      Encoder now = encoder.getItemCount() > 0 ? (Encoder)encoder.getSelectedItem() : config.push_encoder;
      List<Encoder> all = new ArrayList<Encoder>();
      for (Encoder e : Encoder.values()) {
         if (e == Encoder.X264 || e == now || found != null && found.contains(e))
            all.add(e);
      }
      encoder.setModel(new DefaultComboBoxModel<Encoder>(all.toArray(new Encoder[0])));
      select(now);
   }

   private void select(Encoder e) {
      if (((DefaultComboBoxModel<Encoder>)encoder.getModel()).getIndexOf(e) < 0)
         encoder.addItem(e);
      encoder.setSelectedItem(e);
      captions();
   }

   private void captions() {
      Encoder e = (Encoder)encoder.getSelectedItem();
      captions.setText(e != null && e.losesCaptions() ? "Converted video will have no closed captions" : " ");
   }
}
