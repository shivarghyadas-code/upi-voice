#!/usr/bin/env bash
# Automatic test of UPI Voice on a virtual Android phone (run by .github/workflows/test.yml).
# Uses the TEST COPY (debug build) which has a hook to feed fake bank SMS / payment alerts /
# chats into the same code the real app uses, then checks what the app recorded.
set -u
PKG=com.shivarghya.upivoice
APK=app/build/outputs/apk/debug/app-debug.apk
REPORT=test-report.txt
PASS=0
FAIL=0
: > "$REPORT"

say()  { echo "$1" | tee -a "$REPORT"; }
ok()   { say "PASS  $1"; PASS=$((PASS + 1)); }
bad()  { say "FAIL  $1"; FAIL=$((FAIL + 1)); }
hook() { adb shell "am broadcast -n $PKG/.TestHook $1" > /dev/null; sleep 2; }
hist() { adb shell "run-as $PKG cat files/history.tsv" 2> /dev/null; }
prefs() { adb shell "run-as $PKG cat shared_prefs/upivoice.xml" 2> /dev/null; }
count() { hist | awk -F'\t' -v p="$1" '$2 == p' | wc -l | tr -d ' '; }
expect() {  # paise, expected count, description
  local n; n=$(count "$1")
  if [ "$n" = "$2" ]; then ok "$3  (₹$(($1 / 100)) recorded $n×)"; else bad "$3  — expected $2, got $n"; fi
}
T=$(( $(date +%s) * 1000 ))

say "== Installing the test copy"
adb install -r -g "$APK" | tail -1 | tee -a "$REPORT"
adb shell appops set $PKG SYSTEM_ALERT_WINDOW allow
adb logcat -c
adb shell am start -W -n $PKG/.MainActivity > /dev/null
sleep 4

say ""
say "== Bank SMS"
hook "-a sms --es sender VM-SBIUPI --es body 'Dear SBI User, your A/c X1234-credited by Rs.500 on 30Nov26 transfer from RAHUL KUMAR Ref No 633012345678 -SBI' --el sent $((T + 1000))"
expect 50000 1 "1. SBI credit ₹500 is announced"
hook "-a sms --es sender VM-SBIUPI --es body 'Dear SBI User, your A/c X1234-credited by Rs.500 on 30Nov26 transfer from RAHUL KUMAR Ref No 633012345678 -SBI' --el sent $((T + 1000))"
expect 50000 1 "2. The same SMS seen twice is announced once"
hook "-a sms --es sender VM-SBIUPI --es body 'Dear SBI User, your A/c X1234-credited by Rs.500 on 30Nov26 transfer from RAHUL KUMAR Ref No 633012345679 -SBI' --el sent $((T + 2000))"
expect 50000 2 "3. A second ₹500 payment is announced again"
hook "-a sms --es sender VM-SBIUPI --es body 'Dear UPI user A/C X1234 debited by 300.0 on date 30Nov26 trf to GROCERY Refno 633012345680 -SBI' --el sent $((T + 3000))"
expect 30000 0 "4. A debit (money out) is NOT announced"
hook "-a sms --es sender +919876543210 --es body 'Rs.5000 credited to your account. Please check. -SBI' --el sent $((T + 4000))"
expect 500000 0 "5. Fake credit SMS from a phone number is NOT announced"
if prefs | grep -q "FAKE CREDIT"; then ok "6. Fake credit SMS raises a scam warning"; else bad "6. Fake credit SMS raises a scam warning"; fi
hook "-a sms --es sender AD-HDFCBK --es body 'Your OTP is 482913 for txn of Rs 999.00. Do not share it with anyone.' --el sent $((T + 5000))"
expect 99900 0 "7. An OTP SMS is NOT announced"
for k in 1 2 3; do
  hook "-a sms --es sender AD-PNBSMS --es body 'Ac XXXXXXXX1234 Credited with Rs.100.00, 30-11-2026 thru UPI:63301234567$k. Aval Bal Rs.1234.00 CR. -PNB' --el sent $((T + 6000 + k))"
done
expect 10000 3 "8. Three ₹100 PNB credits (no names) are all announced"

say ""
say "== Google Pay alert + bank SMS"
GPAY=com.google.android.apps.nbu.paisa.user
hook "-a alert --es pkg $GPAY --es text 'Amit Das
Paid you ₹50' --el when $((T + 7000))"
expect 5000 1 "9. Google Pay alert ₹50 is announced"
hook "-a sms --es sender VM-SBIUPI --es body 'Dear SBI User, your A/c X1234-credited by Rs.50 on 30Nov26 transfer from AMIT DAS Ref No 633012345690 -SBI' --el sent $((T + 8000))"
expect 5000 1 "10. Its bank SMS is NOT announced a second time"
hook "-a alert --es pkg $GPAY --es text 'Rahul Kumar
Paid you ₹70' --el when $((T + 9000))"
hook "-a sms --es sender VM-SBIUPI --es body 'Dear SBI User, your A/c X1234-credited by Rs.70 on 30Nov26 transfer from SHILPA ROY Ref No 633012345691 -SBI' --el sent $((T + 10000))"
expect 7000 2 "11. Two customers paying ₹70 (alert from one, SMS from other) are both announced"
hook "-a alert --es pkg $GPAY --es text 'Rahul Kumar
Paid you ₹20' --el when $((T + 11000))"
hook "-a alert --es pkg $GPAY --es text 'Rahul Kumar
Paid you ₹20' --el when $((T + 12000))"
expect 2000 2 "12. Same person paying ₹20 twice (identical alerts) is announced twice"

say ""
say "== Scam message"
hook "-a chat --es pkg com.whatsapp --es text 'RTO Traffic Challan.apk'"
if prefs | grep -q "APP FILE"; then ok "13. WhatsApp .apk file raises a scam warning"; else bad "13. WhatsApp .apk file raises a scam warning"; fi

say ""
say "== UPI QR screen shows the full green screen on a bank-confirmed credit"
adb shell am start -W -n $PKG/.QrActivity > /dev/null
sleep 2
adb logcat -c
# (the test command waits until the voice finishes, so check Android's log of opened screens
#  instead of looking at the screen at one moment)
adb shell "am broadcast -n $PKG/.TestHook -a sms --es sender VM-SBIUPI --es body 'Dear SBI User, your A/c X1234-credited by Rs.1 on 30Nov26 transfer from SHIVARGHYA DAS Ref No 633012345699 -SBI' --el sent $((T + 13000))" > /dev/null
sleep 2
if adb logcat -d | grep -q "START.*$PKG/.ConfirmActivity"; then
  ok "15. Full green screen (✓, amount, name, bank) appears over the UPI QR screen"
else
  bad "15. Full green screen did not appear over the UPI QR screen"
fi
sleep 4
if adb shell dumpsys activity activities | grep "mResumedActivity\|topResumedActivity" | grep -q "QrActivity"; then
  ok "16. After 4 seconds it closes and the UPI QR screen is back"
else
  bad "16. UPI QR screen did not come back after the green screen"
  adb shell dumpsys activity activities | grep -i "resumed" | head -5 | tee -a "$REPORT"
fi

say ""
say "== Payment while ANOTHER app is open: green screen drawn on top"
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard 2> /dev/null
adb shell am start -W -a android.settings.SETTINGS > /dev/null      # some other app in front
sleep 2
adb logcat -c
adb shell "am broadcast -n $PKG/.TestHook -a sms --es sender VM-SBIUPI --es body 'Dear SBI User, your A/c X1234-credited by Rs.2 on 30Nov26 transfer from SHIVARGHYA DAS Ref No 633012345700 -SBI' --el sent $((T + 14000))" > /dev/null
sleep 2
HOW=$(adb logcat -d -s UPIVoiceConfirm:I | grep -o "shown.*" | head -1)
if [ -n "$HOW" ]; then ok "17. Green screen with another app open — $HOW"; else bad "17. No green screen with another app open"; fi

say ""
say "== Green screen for a Google Pay alert (no bank SMS) and only ONCE per payment"
adb shell am start -W -a android.settings.SETTINGS > /dev/null
sleep 2
adb logcat -c
adb shell "am broadcast -n $PKG/.TestHook -a alert --es pkg $GPAY --es text 'Shivarghya Das
Paid you ₹3' --el when $((T + 15000))" > /dev/null
sleep 2
N=$(adb logcat -d -s UPIVoiceConfirm:I | grep -c "shown")
if [ "$N" -ge 1 ]; then ok "18. Google Pay alert alone shows the green screen"; else bad "18. Google Pay alert alone did not show the green screen"; fi
adb shell "am broadcast -n $PKG/.TestHook -a sms --es sender VM-SBIUPI --es body 'Dear SBI User, your A/c X1234-credited by Rs.3 on 30Nov26 transfer from SHIVARGHYA DAS Ref No 633012345701 -SBI' --el sent $((T + 16000))" > /dev/null
sleep 2
N=$(adb logcat -d -s UPIVoiceConfirm:I | grep -c "shown")
if [ "$N" = "1" ]; then ok "19. Its bank SMS does not show a second green screen (shown once)"; else bad "19. Green screen shown $N times for one payment"; fi

say ""
say "== Every screen opens without crashing"
for cls in QrActivity HistoryActivity BankSmsActivity SafetyActivity PaymentCheckActivity PayActivity; do
  adb shell am start -W -n $PKG/.MainActivity > /dev/null
  sleep 1
  hook "-a open --es cls $cls"
  sleep 2
done
adb shell am start -W -n $PKG/.MainActivity > /dev/null
sleep 2
CRASHES=$(adb logcat -d -b crash 2> /dev/null | grep -c "$PKG")
if [ "$CRASHES" = "0" ] && ! prefs | grep -q 'name="crash"'; then
  ok "14. No crashes (all screens + all tests)"
else
  bad "14. App crashed — details:"
  adb logcat -d -b crash | grep -A25 "$PKG" | head -60 | tee -a "$REPORT"
  prefs | grep -A3 'name="crash"' | head -20 | tee -a "$REPORT"
fi

say ""
say "== RESULT: $PASS passed, $FAIL failed"
say "-- what the app recorded (history):"
hist | tee -a "$REPORT"
[ "$FAIL" = "0" ]
