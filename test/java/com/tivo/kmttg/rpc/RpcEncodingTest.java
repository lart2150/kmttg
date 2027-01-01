package com.tivo.kmttg.rpc;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

import com.tivo.kmttg.JSON.JSONObject;

class RpcEncodingTest {
   @Test void bodyIsAsciiAndStillMeansTheSame() throws Exception {
      JSONObject json = new JSONObject();
      json.put("keyword", "A Total Cr\u00eape \u2019\ud83c\udf70");
      String s = TiVoRPC.escapeNonAscii(json.toString());
      assertEquals(s.length(), s.getBytes(StandardCharsets.UTF_8).length);
      assertEquals(json.getString("keyword"), new JSONObject(s).getString("keyword"));
   }
}
