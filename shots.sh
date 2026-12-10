P=de.schreiner.erinermich
s(){ sleep 2; adb exec-out screencap -p > shots/$1.png; }
t(){ # Tippen auf Element mit Text $1
  adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb shell cat /sdcard/u.xml > /tmp/u.xml
  python3 - "$1" <<'P' > /tmp/xy
import re,sys
x=open('/tmp/u.xml').read()
N=re.findall(r'<node [^>]*>',x); q=re.escape(sys.argv[1])
h=[n for n in N if re.search(r'(text|content-desc)="'+q,n,re.I)] or [n for n in N if re.search(r'(text|content-desc)="[^"]*'+q,n,re.I)]
if h:
    a=list(map(int,re.findall(r'\d+',re.search(r'bounds="([^"]*)"',h[0])[1]))); print((a[0]+a[2])//2,(a[1]+a[3])//2)
P
  echo "tap $1: $(cat /tmp/xy)" >> shots/log.txt; adb shell input tap $(cat /tmp/xy); sleep 1; }
adb root; sleep 3
adb shell settings put global time_zone Europe/Berlin; adb shell setprop persist.sys.timezone Europe/Berlin
adb install -r erinermich/app/build/outputs/apk/release/app-release.apk
adb shell pm grant $P android.permission.POST_NOTIFICATIONS
adb shell dumpsys deviceidle whitelist +$P
adb shell am start -W -n $P/.MainActivity; s 1-leer
t "Neue Erinnerung"; sleep 1; adb shell input text "Leim%skaufen"; s 2-tastatur
t "In 30 Min"; s 3-neu
t "Uhrzeit"; s 4-uhr; adb shell input keyevent 4; sleep 1
t "Min erinnern"; sleep 4
for x in "Berichtsheft%sschreiben" "Muell%srausbringen"; do t "Neue Erinnerung"; sleep 1; adb shell input text "$x"; t "08:00"; adb shell input swipe 500 1500 500 600; sleep 1; t "chentlich"; t "Speichern"; sleep 4; done
t "Neue Erinnerung"; sleep 1; adb shell input text "Oma%sanrufen"; t "In 10 Min"; t "Min erinnern"; sleep 4
s 5-liste
adb shell input keyevent 3
NOW=$(adb shell date +%s); adb shell date @$((NOW+660)); sleep 25
adb shell dumpsys alarm | grep -A4 $P | head -30 >> shots/log.txt
adb shell cmd statusbar expand-notifications; s 6-nachricht
adb shell dumpsys notification --noredact | grep -A60 "pkg=$P" | grep -iE "title|text|actions|\[[0-9]\]" | head -20 >> shots/log.txt
t "Nochmal in"; s 7-nach-snooze
adb shell cmd statusbar collapse; adb shell am start -W -n $P/.MainActivity; s 8-liste-snooze
adb shell input keyevent 3
NOW=$(adb shell date +%s); adb shell date @$((NOW+620)); sleep 25
adb shell am start -W -n $P/.MainActivity; s 9-zettel
t "ter …"; s 10-spaeter; adb shell input keyevent 4; sleep 1
t "Erledigt"; s 11-erledigt
t "Einstellungen"; s 12-einstellungen; adb shell input keyevent 4
adb shell run-as $P true 2>/dev/null; adb shell cat /data/data/$P/shared_prefs/erinnerungen.xml >> shots/log.txt
adb logcat -d -b crash > shots/crash.txt
adb reboot; adb wait-for-device; sleep 60
adb shell dumpsys alarm | grep $P | head >> shots/log.txt
true
