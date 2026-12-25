package io.github.gassanhirra.depthlauncher;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.Locale;

/**
 * Current weather from Open-Meteo (free, no account, no API key). Only the city's coordinates are
 * sent. Call from a background thread.
 */
final class Weather {
    private Weather() { }

    /** Current conditions plus a 4-day forecast ("current" and "daily" objects). */
    static JSONObject fetch(double lat, double lon, boolean fahrenheit) throws Exception {
        String url = String.format(Locale.US,
                "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f"
                        + "&current=temperature_2m,weather_code"
                        + "&daily=weather_code,temperature_2m_max,temperature_2m_min"
                        + "&forecast_days=4&timezone=auto&temperature_unit=%s",
                lat, lon, fahrenheit ? "fahrenheit" : "celsius");
        return new JSONObject(get(url));
    }

    /** Returns {display name, lat, lon}, or null if the city wasn't found. */
    static String[] geocode(String city) throws Exception {
        String url = "https://geocoding-api.open-meteo.com/v1/search?count=1&format=json&name="
                + URLEncoder.encode(city, "UTF-8");
        JSONObject j = new JSONObject(get(url));
        JSONArray r = j.optJSONArray("results");
        if (r == null || r.length() == 0) return null;
        JSONObject o = r.getJSONObject(0);
        String name = o.optString("name", city);
        String country = o.optString("country", "");
        return new String[]{country.isEmpty() ? name : name + ", " + country,
                String.valueOf(o.getDouble("latitude")), String.valueOf(o.getDouble("longitude"))};
    }

    private static String get(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(8000);
        c.setRequestProperty("User-Agent", "DepthLauncher");
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            return out.toString("UTF-8");
        } finally {
            c.disconnect();
        }
    }

    /** WMO weather code → short description. */
    static String describe(int code) {
        if (code == 0) return "Clear";
        if (code <= 2) return "Partly cloudy";
        if (code == 3) return "Cloudy";
        if (code == 45 || code == 48) return "Fog";
        if (code >= 51 && code <= 57) return "Drizzle";
        if (code >= 61 && code <= 67) return "Rain";
        if (code >= 71 && code <= 77) return "Snow";
        if (code >= 80 && code <= 82) return "Showers";
        if (code >= 85 && code <= 86) return "Snow showers";
        if (code >= 95) return "Thunderstorm";
        return "";
    }

    static String glyph(int code, boolean night) {
        if (code == 0) return night ? "☾" : "☀";
        if (code <= 2) return night ? "☁" : "⛅";
        if (code == 3 || code == 45 || code == 48) return "☁";
        if (code >= 71 && code <= 77 || code == 85 || code == 86) return "❄";
        if (code >= 95) return "⚡";
        return "☂";
    }
}
