# 由 run.py 通过 SSH 传入。只在 Termux 私有目录中运行，不请求 root 或修改系统调度策略。
set -euo pipefail
umask 077
ulimit -c 0
cpu=$1
iterations=$2
warm=$3
reps=$4
vm=/apex/com.android.art/bin/dalvikvm64
[[ -x $vm && $(/system/bin/getprop ro.build.version.sdk) -ge 35 ]]
[[ $HOME == /data/data/com.termux/files/home || $HOME == /data/user/0/com.termux/files/home ]]
d=$(mktemp -d "$HOME/.vibe-benchmark.XXXXXXXX")
cleanup() {
    cd "$HOME"
    rm -f -- "$d"/{0.zip,1.zip,2.zip,checksums,plan}
    rmdir -- "$d"
    echo CLEAN
}
trap cleanup EXIT
trap 'exit 130' HUP INT TERM
cd "$d"
tar -xf -
sha256sum -c checksums
chmod 400 ./*.zip
echo "DEVICE $(/system/bin/getprop ro.product.model) | $(/system/bin/getprop ro.build.display.id)"
freq=/sys/devices/system/cpu/cpu$cpu/cpufreq
echo "CPU $cpu $(<"$freq/scaling_governor") $(<"$freq/cpuinfo_max_freq")"
zones=()
for file in /sys/class/thermal/thermal_zone*/type; do
    if read -r kind < "$file"; then
        case "$kind" in
            cpu[0-9]*-*-usr) zones+=("$(dirname "$file")/temp") ;;
            battery) battery=$(dirname "$file")/temp ;;
        esac
    fi
done
# 以最热的 CPU 传感器为准。传感器不可读时拒绝把数据标为受控测量。
(( ${#zones[@]} > 0 )) && [[ -r $battery ]] || { echo "Missing thermal sensors" >&2; exit 1; }
read_env() {
    peak=0
    for file in "${zones[@]}"; do
        read -r value < "$file"
        if (( value > peak )); then peak=$value; fi
    done
    read -r bat < "$battery"
    read -r khz < "$freq/scaling_cur_freq"
    read -r limit < "$freq/scaling_max_freq"
    (( peak > 0 && bat > 0 && khz > 0 && limit > 0 ))
}
battery_info() {
    info=$(timeout 10s termux-battery-status </dev/null)
    echo "BATTERY $(printf '%s' "$info" | tr -d '\r\n')"
}
cool_down() {
    for ((attempt=0; attempt<=30; attempt++)); do
        read_env
        if (( peak <= 45000 && bat <= 38000 )); then break; fi
        if (( attempt == 30 )); then echo "Cooling timeout: $peak $bat" >&2; exit 1; fi
        sleep 2
    done
    start="$peak $bat $khz $limit $attempt"
}
while read -r phase block slot build jobs; do
    echo "FORK $phase $block $slot $build"
    battery_info
    read -r -a tasks <<< "$jobs"
    for trial in 1 2; do
        cool_down
        rc=0
        output=$(timeout -k 5s 120s taskset -c "$cpu" env -u LD_PRELOAD -u LD_LIBRARY_PATH \
            "$vm" -Xms16m -Xmx192m -Xusejit:true -cp "$d/$build.zip" \
            ArtBenchmark "$cpu" "$iterations" "$warm" "$reps" "${tasks[@]}" </dev/null 2>&1) || rc=$?
        if (( rc == 0 )); then
            echo "START $start"
            printf '%s\n' "$output"
            break
        fi
        # 只对明确的分配计数故障重启一次。保留废弃记录，耗时和计算错误均不能触发重测。
        if (( rc == 65 && trial == 1 )) && [[ $output == *INVALID_ALLOCATION* ]]; then
            echo "RETRY $start"
            printf '%s\n' "$output" | sed 's/^/REJECTED /'
        else
            printf '%s\n' "$output"
            exit "$rc"
        fi
    done
    read_env
    echo "END $peak $bat $khz $limit"
    if (( peak > 65000 || bat > 40000 )); then echo "Temperature limit" >&2; exit 1; fi
done < plan
battery_info
echo COMPLETE
