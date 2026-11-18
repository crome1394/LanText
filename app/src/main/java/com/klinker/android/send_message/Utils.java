package com.klinker.android.send_message;

import android.annotation.SuppressLint;
import android.content.Context;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyManager;

public class Utils {
    /** This phone's own number, so a group MMS can leave it out of the recipients. */
    @SuppressLint("HardwareIds")
    public static String getMyPhoneNumberFromSubscription(Context context, int subscriptionId) {
        try {
            TelephonyManager tm = context.getSystemService(TelephonyManager.class);
            if (tm == null) return "";
            if (subscriptionId != SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
                tm = tm.createForSubscriptionId(subscriptionId);
            }
            String n = tm.getLine1Number();
            return n == null ? "" : n;
        } catch (SecurityException e) {
            // No phone-number permission. The caller falls back to the number it already knows.
            return "";
        } catch (Exception e) {
            return "";
        }
    }
}
