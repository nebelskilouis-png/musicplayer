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
sleep 60; adb root; sleep 3
adb shell settings put global time_zone Europe/Berlin; adb shell setprop persist.sys.timezone Europe/Berlin
adb install -r erinermich/app/build/outputs/apk/release/app-release.apk
adb shell pm grant $P android.permission.POST_NOTIFICATIONS
adb shell dumpsys deviceidle whitelist +$P
D=/data/data/$P/shared_prefs; adb shell am start -W -n $P/.MainActivity; sleep 2; adb shell am force-stop $P
cat > /tmp/e.xml <<X
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map><int name="lastId" value="2" /><string name="list">[{&quot;id&quot;:1,&quot;text&quot;:&quot;Alt Mo-Fr&quot;,&quot;start&quot;:1797490800000,&quot;rep&quot;:&quot;WORKDAYS&quot;,&quot;due&quot;:1797490800000},{&quot;id&quot;:2,&quot;text&quot;:&quot;Alt woche&quot;,&quot;start&quot;:1796281200000,&quot;rep&quot;:&quot;WEEKLY&quot;,&quot;due&quot;:1797490800000}]</string></map>
X
U=$(adb shell stat -c %u /data/data/$P); adb shell mkdir -p $D; adb push /tmp/e.xml $D/erinnerungen.xml; adb shell chown -R $U:$U $D; adb shell restorecon -R $D
adb shell settings put global hide_error_dialogs 1; adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS; adb shell am start -W -n $P/.MainActivity; sleep 5; s 1-altdaten
t "Neue Erinnerung"; sleep 1; adb shell input text "Muell%srausbringen"; t "Morgen 08:00"; adb shell input swipe 500 1500 500 600; sleep 1
t "Bestimmte"; adb shell input swipe 500 1500 500 600; s 2-tage
t "Montag"; t "Mittwoch"; s 3-mehr
t "Speichern"; sleep 4; s 4-liste
t "Alt woche"; sleep 1; adb shell input swipe 500 1500 500 600; t "Montag"; s 5-alt
adb shell cat $D/erinnerungen.xml >> shots/log.txt; adb logcat -d -b crash > shots/crash.txt
true
