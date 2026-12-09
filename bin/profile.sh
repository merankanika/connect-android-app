# . bin/profile.sh - выполни один раз после подключения по SSH
busybox() { ( exec -a busybox libbusybox.so "$@" ); }
bb() { busybox "$@"; }
myip() {
  : > "/storage/emulated/0/Documents/Connect/.refresh_myip" 2>/dev/null
  i=0
  while [ -f "/storage/emulated/0/Documents/Connect/.refresh_myip" ] && [ $i -lt 3 ]; do sleep 1; i=$((i+1)); done
  cat "/storage/emulated/0/Documents/Connect/network.txt" 2>/dev/null || echo 'ещё не создан - подожди немного после старта FRP-сервиса'
}
sysinfo() {
  : > "/storage/emulated/0/Documents/Connect/.refresh_sysinfo" 2>/dev/null
  i=0
  while [ -f "/storage/emulated/0/Documents/Connect/.refresh_sysinfo" ] && [ $i -lt 3 ]; do sleep 1; i=$((i+1)); done
  cat "/storage/emulated/0/Documents/Connect/sysinfo.txt" 2>/dev/null || echo 'ещё не создан - подожди немного после старта FRP-сервиса'
}
systeminfo() { sysinfo; }
echo 'busybox (он же bb), myip, sysinfo, systeminfo готовы'
