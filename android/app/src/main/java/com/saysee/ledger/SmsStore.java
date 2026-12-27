package com.saysee.ledger;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Build;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Keeps bank SMS on the phone until the app files them into the "to sort" list. */
public final class SmsStore {
    private static final String PREFS = "ledger_sms";
    private static final String KEY = "queue";
    private static final int MAX = 300;
    static final String CHANNEL = "bank_sms";

    private static final Pattern AMOUNT = Pattern.compile("(?:rs\\.?|inr|₹)\\s*([\\d,]+(?:\\.\\d{1,2})?)", Pattern.CASE_INSENSITIVE);
    private static final Pattern MONEY_WORD = Pattern.compile("\\b(debited|credited|spent|sent|withdrawn|received|paid|deducted|refund(?:ed|s)?|deposited|purchase|txn|cash ?back|reversal|reversed|emi|converted)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern SKIP_HARD = Pattern.compile("\\b(otp|one[- ]time password|verification code|passcode|cvv)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern SKIP_PROMO = Pattern.compile("pre-?approved|apply now|\\boffer\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern STRONG_TXN = Pattern.compile("\\b(debited|credited|spent|withdrawn|deducted|paid\\s+(?:to|at|via)|txn|upi|neft|imps|rtgs|avl\\.?\\s*bal|available\\s+bal)\\b", Pattern.CASE_INSENSITIVE);
    /* personal numbers (+91XXXXXXXXXX / 10 digits) are skipped; banks send from IDs like AX-KOTAKB */
    private static final Pattern PERSON = Pattern.compile("^\\+?\\d{10,13}$");

    private SmsStore() { }

    /** Quick on-phone check. The app runs the full reader (and ignores anything not a completed payment). */
    static boolean looksFinancial(String sender, String body) {
        if (body == null || body.length() < 20) return false;
        if (sender != null && PERSON.matcher(sender.replace(" ", "")).matches()) return false;
        if (SKIP_HARD.matcher(body).find()) return false;
        /* Banks often append promo footers ("pre-approved offer") to real debit/credit alerts; keep them if a strong txn verb is present. */
        if (SKIP_PROMO.matcher(body).find() && !STRONG_TXN.matcher(body).find()) return false;
        return AMOUNT.matcher(body).find() && MONEY_WORD.matcher(body).find();
    }

    /** Formats a numeric string with Indian comma grouping (e.g. 100000 -> 1,00,000, 125450.50 -> 1,25,450.50). */
    static String formatINR(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String clean = raw.replace(",", "").trim();
        String intPart = clean;
        String decPart = "";
        int dot = clean.indexOf('.');
        if (dot >= 0) {
            intPart = clean.substring(0, dot);
            decPart = clean.substring(dot);
            if (decPart.equals(".00") || decPart.equals(".0")) decPart = "";
        }
        int len = intPart.length();
        if (len <= 3) return intPart + decPart;
        String last3 = intPart.substring(len - 3);
        String rest = intPart.substring(0, len - 3);
        StringBuilder sb = new StringBuilder();
        int rLen = rest.length();
        int rem = rLen % 2;
        if (rem > 0) {
            sb.append(rest, 0, rem);
            if (rLen > rem) sb.append(',');
        }
        for (int i = rem; i < rLen; i += 2) {
            sb.append(rest, i, i + 2);
            if (i + 2 < rLen) sb.append(',');
        }
        sb.append(',').append(last3).append(decPart);
        return sb.toString();
    }

    /** last SMS this phone handed to Ledger, for the status line in Settings → Phone app */
    static void noteLast(Context c, String sender, boolean kept) {
        try {
            JSONObject o = new JSONObject();
            o.put("at", now()); o.put("from", sender == null ? "" : sender); o.put("kept", kept);
            c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("last", o.toString()).apply();
        } catch (Exception ignored) { }
    }

    static String last(Context c) { return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("last", ""); }

    static String now() { return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date()); }
    static String fmt(long ms) { return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date(ms)); }

    static synchronized void add(Context c, String body, String ts) { add(c, body, ts, ""); }

    /** sender = the SMS sender ID (e.g. VM-IRCTCI), so the app can tell who a refund is from */
    static synchronized void add(Context c, String body, String ts, String sender) {
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        try {
            JSONArray a = new JSONArray(p.getString(KEY, "[]"));
            for (int i = 0; i < a.length(); i++) if (body.equals(a.getJSONObject(i).optString("raw"))) return;
            JSONObject o = new JSONObject();
            o.put("raw", body);
            o.put("ts", ts);
            o.put("from", sender == null ? "" : sender);
            a.put(o);
            while (a.length() > MAX) a.remove(0);
            p.edit().putString(KEY, a.toString()).apply();
        } catch (Exception ignored) { }
    }

    static synchronized String take(Context c) {
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String s = p.getString(KEY, "[]");
        p.edit().putString(KEY, "[]").apply();
        return s;
    }

    static void notify(Context c, String body) {
        if (Build.VERSION.SDK_INT >= 33 && c.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return;
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Bank messages", NotificationManager.IMPORTANCE_DEFAULT);
            ch.setDescription("A note when a bank payment SMS is saved to sort");
            nm.createNotificationChannel(ch);
        }
        String amt = "";
        Matcher m = AMOUNT.matcher(body);
        if (m.find()) amt = "₹" + formatINR(m.group(1)) + " ";
        boolean in = Pattern.compile("\\b(credited|received|deposited|refund|cash ?back)", Pattern.CASE_INSENSITIVE).matcher(body).find()
                && !Pattern.compile("\\b(debited|spent|sent)\\b", Pattern.CASE_INSENSITIVE).matcher(body).find();
        /* "refund of Rs 400 initiated, will reflect in 5-7 days": money not here yet, so it goes to the Refunds list, not "to sort" */
        boolean promise = Pattern.compile("\\b(refund|cash ?back|reversal)", Pattern.CASE_INSENSITIVE).matcher(body).find()
                && Pattern.compile("\\b(initiated|processed|will be|will reflect|within \\d|working days|business days|expected)", Pattern.CASE_INSENSITIVE).matcher(body).find()
                && !Pattern.compile("avl\\.? ?bal|available bal", Pattern.CASE_INSENSITIVE).matcher(body).find();
        /* "Payment of Rs 30 has been received on your Credit Card": you paid the card bill, one tap confirms it */
        boolean cardPay = in && Pattern.compile("credit ?card", Pattern.CASE_INSENSITIVE).matcher(body).find()
                && Pattern.compile("\\b(payment|thank)", Pattern.CASE_INSENSITIVE).matcher(body).find()
                && !Pattern.compile("\\b(refund|revers|cash ?back)", Pattern.CASE_INSENSITIVE).matcher(body).find();
        Intent open = new Intent(c, MainActivity.class).putExtra(MainActivity.EXTRA_PENDING, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(c, 1, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        String rawTitle = promise ? amt + "refund on the way" : cardPay ? amt + "card payment received · tap to confirm" : amt + (in ? "received" : "paid") + " · tap to sort";
        /* Truecaller-style color accent: Red for money paid/debited, Green for received/credited, Indigo for refund/card info */
        int accent = (promise || cardPay) ? Color.parseColor("#4F46E5") : (in ? Color.parseColor("#2E7D32") : Color.parseColor("#E53935"));
        CharSequence styledTitle = rawTitle;
        if (!amt.isEmpty()) {
            SpannableString sp = new SpannableString(rawTitle);
            sp.setSpan(new ForegroundColorSpan(accent), 0, amt.trim().length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            styledTitle = sp;
        }
        android.app.Notification n = new android.app.Notification.Builder(c, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_rupee)
                .setColor(accent)
                .setContentTitle(styledTitle)
                .setContentText(promise ? "Brokeless will watch for it and tell you if it's late" : "Brokeless saved this bank message for you")
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build();
        nm.notify(1001, n);
    }
}
