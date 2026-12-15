package org.wwss.msm.provider;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

final class HttpJson {
    private HttpJson() {
    }

    static JsonElement get(String url) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) java.net.URI.create(url).toURL().openConnection();
        conn.setRequestProperty("User-Agent", "msm/1.0 (+https://github.com/wwssaaddwwss/msm)");
        conn.setConnectTimeout(15_000);
        conn.setReadTimeout(30_000);
        int status = conn.getResponseCode();
        if (status != 200) {
            throw new IOException("GET " + url + " failed with HTTP " + status);
        }
        try (InputStream in = conn.getInputStream();
             InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader);
        }
    }
}
