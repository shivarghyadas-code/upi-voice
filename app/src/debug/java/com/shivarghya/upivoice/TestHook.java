package com.shivarghya.upivoice;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * TEST COPY ONLY — exists in the debug build used by the virtual-phone test, never in the
 * downloadable app. Feeds fake bank SMS / payment alerts / chats into the SAME code the real
 * app uses, so the test can check what it decides.
 *
 *   adb shell am broadcast -n com.shivarghya.upivoice/.TestHook -a sms   --es sender VM-SBIUPI --es body "..." --el sent 123
 *   adb shell am broadcast -n com.shivarghya.upivoice/.TestHook -a alert --es pkg <app> --es text "..." --el when 123
 *   adb shell am broadcast -n com.shivarghya.upivoice/.TestHook -a chat  --es pkg com.whatsapp --es text "..."
 *   adb shell am broadcast -n com.shivarghya.upivoice/.TestHook -a open  --es cls HistoryActivity
 */
public class TestHook extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        String a = i.getAction() == null ? "" : i.getAction();
        switch (a) {
            case "sms": {
                final PendingResult pr = goAsync();
                long sent = i.getLongExtra("sent", System.currentTimeMillis());
                SmsHandler.handle(c, i.getStringExtra("sender"), i.getStringExtra("body"), sent,
                        System.currentTimeMillis(), "test", pr::finish);
                break;
            }
            case "alert": {
                String pkg = i.getStringExtra("pkg"), text = i.getStringExtra("text");
                long when = i.getLongExtra("when", System.currentTimeMillis());
                PaymentListenerService.handleAlert(c, pkg, pkg, text, "test|" + pkg + "|" + when + "|" + text.hashCode());
                break;
            }
            case "chat":
                PaymentListenerService.scanChatText(c, i.getStringExtra("pkg"), null, i.getStringExtra("text"));
                break;
            case "open":
                try {
                    c.startActivity(new Intent().setClassName(c, c.getPackageName() + "." + i.getStringExtra("cls"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (RuntimeException e) {
                    CrashLog.save(c, "test open " + i.getStringExtra("cls"), e);
                }
                break;
            default:
        }
    }
}
