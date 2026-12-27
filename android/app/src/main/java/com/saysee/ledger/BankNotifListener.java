package com.saysee.ledger;

import android.app.Notification;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * Fallback bank alert reader for Android phones where sideloaded READ_SMS is blocked
 * or OEM battery killers stop SmsReceiver (Xiaomi, Vivo, Oppo, Realme, OnePlus).
 * Reads only financial alerts from SMS and major Indian bank/UPI apps; ignores OTPs and promos.
 */
public class BankNotifListener extends NotificationListenerService {
    private static final Set<String> ALLOWED_PKGS = new HashSet<>(Arrays.asList(
            "com.google.android.apps.messaging",
            "com.samsung.android.messaging",
            "com.android.mms",
            "com.truecaller",
            "com.miui.mms",
            "com.oneplus.mms",
            "com.vivo.message",
            "com.coloros.mms",
            "com.google.android.apps.nbu.paisa.user",
            "com.phonepe.app",
            "net.one97.paytm",
            "in.org.npci.upiapp",
            "com.csam.icici.bank.imobile",
            "com.snapwork.hdfc",
            "com.sbi.lotusintouch",
            "com.msf.kbank.mobile",
            "com.axis.mobile",
            "com.dreamplug.androidapp"
    ));

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null) return;
        String pkg = sbn.getPackageName();
        if (pkg == null || pkg.equals(getPackageName())) return;
        if (!ALLOWED_PKGS.contains(pkg)) return;
        Notification n = sbn.getNotification();
        if (n == null || n.extras == null) return;
        Bundle ex = n.extras;
        CharSequence titleCs = ex.getCharSequence(Notification.EXTRA_TITLE);
        CharSequence bigCs = ex.getCharSequence(Notification.EXTRA_BIG_TEXT);
        CharSequence textCs = ex.getCharSequence(Notification.EXTRA_TEXT);
        String title = titleCs == null ? "" : titleCs.toString().trim();
        String body = bigCs != null && bigCs.length() > 0 ? bigCs.toString().trim()
                : (textCs == null ? "" : textCs.toString().trim());
        if (body.length() < 15 && !title.isEmpty()) body = title + " " + body;
        if (!SmsStore.looksFinancial(title, body)) return;
        SmsStore.noteLast(this, title.isEmpty() ? pkg : title, true);
        SmsStore.add(this, body, SmsStore.now(), title.isEmpty() ? "Notif" : title);
        if (!MainActivity.ping()) SmsStore.notify(this, body);
    }
}
