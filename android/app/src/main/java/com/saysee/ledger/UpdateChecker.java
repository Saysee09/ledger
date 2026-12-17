package com.saysee.ledger;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Looks at the GitHub Releases of the Ledger repo for a newer APK (test builds also see test releases). */
final class UpdateChecker {
    private static final String API = "https://api.github.com/repos/Saysee09/ledger/releases?per_page=15";
    static final String PREFS = "ledger_update";
    static final String CHANNEL = "app_updates_pop_v2"; /* high importance + vibration + status category: reliably pops up on One UI / Android 14+ */

    private UpdateChecker() { }

    static PackageInfo me(Context c) {
        try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0); } catch (PackageManager.NameNotFoundException e) { return null; }
    }

    @SuppressWarnings("deprecation")
    static int myCode(Context c) {
        PackageInfo p = me(c);
        if (p == null) return 0;
        return Build.VERSION.SDK_INT >= 28 ? (int) p.getLongVersionCode() : p.versionCode;
    }

    static String myName(Context c) { PackageInfo p = me(c); return p == null ? "" : p.versionName; }

    static boolean isTest(Context c) { return myName(c).contains("test"); }

    /** "Get test builds": on by default for anyone who has ever run a test build (older live builds were labelled test too) */
    static boolean beta(Context c) {
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (!p.contains("beta")) p.edit().putBoolean("beta", isTest(c)).apply();
        return p.getBoolean("beta", false) || isTest(c);
    }

    static void setBeta(Context c, boolean on) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("beta", on).putString("latest", "").apply();
    }

    private static String get(String url) throws Exception {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        h.setConnectTimeout(10000);
        h.setReadTimeout(20000);
        h.setRequestProperty("Accept", "application/vnd.github+json");
        h.setRequestProperty("User-Agent", "Brokeless-Android");
        if (h.getResponseCode() != 200) throw new Exception("HTTP " + h.getResponseCode());
        InputStream in = h.getInputStream();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] b = new byte[16384];
        int n;
        while ((n = in.read(b)) > 0) out.write(b, 0, n);
        in.close();
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    /** Newest release newer than the installed app, or null. Saved so the app can show it offline. */
    static JSONObject check(Context c) {
        if (BuildConfig.PLAY) return null; // Google Play delivers updates for the Play build
        try {
            JSONArray a = new JSONArray(get(API));
            int mine = myCode(c);
            boolean test = beta(c);
            JSONObject best = null;
            int bestN = mine;
            for (int i = 0; i < a.length(); i++) {
                JSONObject r = a.getJSONObject(i);
                if (r.optBoolean("draft")) continue;
                boolean pre = r.optBoolean("prerelease");
                if (pre && !test) continue;
                String tag = r.optString("tag_name");
                int dash = tag.lastIndexOf('-');
                int n;
                try { n = Integer.parseInt(tag.substring(dash + 1)); } catch (Exception e) { continue; }
                if (n <= bestN) continue;
                String url = "";
                long size = 0;
                JSONArray as = r.optJSONArray("assets");
                if (as != null) for (int j = 0; j < as.length(); j++) {
                    JSONObject x = as.getJSONObject(j);
                    if (x.optString("name").endsWith(".apk")) { url = x.optString("browser_download_url"); size = x.optLong("size"); break; }
                }
                if (url.isEmpty()) continue;
                best = new JSONObject();
                best.put("tag", tag);
                best.put("n", n);
                best.put("name", r.optString("name"));
                best.put("date", r.optString("published_at"));
                best.put("notes", r.optString("body"));
                best.put("url", url);
                best.put("size", size);
                best.put("test", pre);
                best.put("page", r.optString("html_url"));
                bestN = n;
            }
            SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            p.edit().putString("latest", best == null ? "" : best.toString()).putLong("checked", System.currentTimeMillis()).apply();
            return best;
        } catch (Exception e) {
            return null;
        }
    }

    /** What the last check found, if it is still newer than what is installed. */
    static String saved(Context c) {
        try {
            String s = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("latest", "");
            if (s.isEmpty()) return "";
            JSONObject o = new JSONObject(s);
            return o.optInt("n") > myCode(c) ? s : "";
        } catch (Exception e) { return ""; }
    }

    /** one phone notification per new version */
    static void notifyOnce(Context c, JSONObject u) {
        if (u == null) return;
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String tag = u.optString("tag");
        /* once per version, plus one reminder 2 days later if it is still not installed */
        boolean again = tag.equals(p.getString("notified", ""));
        if (again && (p.getBoolean("reminded", false) || System.currentTimeMillis() - p.getLong("notifiedAt", 0) < 2L * 86400000L)) return;
        if (Build.VERSION.SDK_INT >= 33 && c.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return;
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null || !nm.areNotificationsEnabled()) return;
        try { if (nm.getNotificationChannel("app_updates") != null) nm.deleteNotificationChannel("app_updates"); } catch (Exception ignored) { }
        try { if (nm.getNotificationChannel("app_updates_pop") != null) nm.deleteNotificationChannel("app_updates_pop"); } catch (Exception ignored) { }
        if (nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "App updates", NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("When a new version of Brokeless is ready to install");
            ch.enableVibration(true);
            ch.setLockscreenVisibility(android.app.Notification.VISIBILITY_PUBLIC);
            nm.createNotificationChannel(ch);
        }
        Intent open = new Intent(c, MainActivity.class).setAction("ledger.widget.update").putExtra(Widgets.EXTRA, "update")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(c, 50, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        String first = "";
        for (String line : u.optString("notes").split("\n")) { String t = line.replaceAll("^[#*\\-\\s]+", "").trim(); if (!t.isEmpty() && !t.toLowerCase().startsWith("ledger") && !t.toLowerCase().startsWith("brokeless")) { first = t; break; } }
        android.app.Notification n = new android.app.Notification.Builder(c, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_rupee)
                .setContentTitle((again ? "Still waiting: " : "") + "Brokeless " + u.optString("tag").replaceAll("\\D+", ".").replaceAll("^\\.", "8.0.") + " is ready · tap to install")
                .setContentText(first.isEmpty() ? "See what's new" : first)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .setCategory(android.app.Notification.CATEGORY_STATUS)
                .setVisibility(android.app.Notification.VISIBILITY_PUBLIC)
                .setDefaults(android.app.Notification.DEFAULT_ALL)
                .build();
        nm.notify(2001, n);
        if (again) p.edit().putBoolean("reminded", true).apply();
        else p.edit().putString("notified", tag).putLong("notifiedAt", System.currentTimeMillis()).putBoolean("reminded", false).apply();
    }

    /** Extra check soon (e.g. when any SMS arrives), at most once every 2 hours, so a new version is not missed for long when Android delays the regular check. */
    static void kick(Context c) {
        try {
            if (BuildConfig.PLAY) return;
            SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            if (System.currentTimeMillis() - p.getLong("checked", 0) < 2L * 3600000L) return;
            androidx.work.OneTimeWorkRequest w = new androidx.work.OneTimeWorkRequest.Builder(UpdateWorker.class)
                    .setConstraints(new androidx.work.Constraints.Builder().setRequiredNetworkType(androidx.work.NetworkType.CONNECTED).build()).build();
            androidx.work.WorkManager.getInstance(c).enqueueUniqueWork("ledger-update-now", androidx.work.ExistingWorkPolicy.KEEP, w);
        } catch (Exception ignored) { }
    }

    /** On or after the 1st (from 8 am), once a month: "Your October money report is ready". Off when the user turned it off or the month had no entries. */
    static void monthReport(Context c) {
        try {
            SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            java.util.Calendar cal = java.util.Calendar.getInstance();
            String ym = String.format(java.util.Locale.US, "%04d-%02d", cal.get(java.util.Calendar.YEAR), cal.get(java.util.Calendar.MONTH) + 1);
            String had = p.getString("rpHad", "");
            if (!p.getBoolean("rpOn", true) || ym.equals(p.getString("rpDone", "")) || had.isEmpty() || had.compareTo(ym) >= 0) return;
            if (cal.get(java.util.Calendar.HOUR_OF_DAY) < 8) return;
            if (Build.VERSION.SDK_INT >= 33 && c.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return;
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (nm.getNotificationChannel("reports") == null) {
                NotificationChannel ch = new NotificationChannel("reports", "Monthly report", NotificationManager.IMPORTANCE_DEFAULT);
                ch.setDescription("On the 1st, when last month's summary is ready");
                nm.createNotificationChannel(ch);
            }
            cal.add(java.util.Calendar.MONTH, -1);
            String name = new java.text.SimpleDateFormat("MMMM", java.util.Locale.ENGLISH).format(cal.getTime());
            Intent open = new Intent(c, MainActivity.class).setAction("ledger.widget.report").putExtra(Widgets.EXTRA, "report")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent pi = PendingIntent.getActivity(c, 51, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            android.app.Notification n = new android.app.Notification.Builder(c, "reports")
                    .setSmallIcon(R.drawable.ic_stat_rupee)
                    .setContentTitle("Your " + name + " money report is ready")
                    .setContentText("Spent, saved and top categories · tap to open")
                    .setAutoCancel(true)
                    .setContentIntent(pi)
                    .build();
            nm.notify(2003, n);
            p.edit().putString("rpDone", ym).apply();
        } catch (Exception ignored) { }
    }

    /** Called by the app each time it opens: is the reminder wanted, and does the current month have entries (it is "last month" on the 1st). */
    static void monthReportSet(Context c, boolean on, boolean hasData) {
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        SharedPreferences.Editor e = p.edit().putBoolean("rpOn", on);
        if (hasData) {
            java.util.Calendar cal = java.util.Calendar.getInstance();
            e.putString("rpHad", String.format(java.util.Locale.US, "%04d-%02d", cal.get(java.util.Calendar.YEAR), cal.get(java.util.Calendar.MONTH) + 1));
        }
        e.apply();
    }
}
