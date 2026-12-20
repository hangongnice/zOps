# Interface metadata only. Do not return credentials, neighbours or the routing table.
set -eu
export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin LC_ALL=C
command -v ip >/dev/null || exit 1
wg=UNKNOWN
if [ -d /sys/module/wireguard ] || (command -v modinfo >/dev/null && modinfo wireguard >/dev/null 2>&1); then
    wg=SUPPORTED
elif command -v modinfo >/dev/null; then wg=UNAVAILABLE; fi
route=$(ip -4 route show default | awk 'NR==1{for(i=1;i<NF;i++)if($i=="dev"){print $(i+1);exit}}')
printf 'META %s %s\n' "$wg" "${route:--}"
routes=$(ip -4 route show table main) || exit 1
printf '%s\n' "$routes" | awk '$1 ~ /^[0-9.]+\/[0-9]+$/ && $0 !~ /dev (cni0|flannel\.|kube-ipvs)/ {print $1}' |
    awk -F'[./]' '{bits=$5; if(bits<8)next
        if ($1==10 && ((bits<=15 && int($2/(2^(16-bits)))==int(42/(2^(16-bits)))) || $2==42 || $2==43)) print "CONFLICT",$0}'
links=$(ip -o -4 addr show scope global) || exit 1
printf '%s\n' "$links" | awk '$3=="inet" && $0 !~ / tentative | dadfailed | deprecated / {split($2,n,"@"); print n[1],$4}' |
while read -r nic cidr; do
    case "$nic" in ''|*[!a-zA-Z0-9_.-]*|.|..) continue;; esac
    info=$(ip -o -d link show dev "$nic" 2>/dev/null) || continue
    mtu=$(cat "/sys/class/net/$nic/mtu" 2>/dev/null) || continue
    up=0
    case "$info" in *'<UP,'*|*',UP,'*|*',UP>'*) up=1;; esac
    kind=LAN
    case "$nic" in lo|docker*|veth*|br-*|cni*|flannel*|kube-*|cali*|virbr*) kind=BRIDGE;; esac
    case " $info " in *' wireguard '*|*' tun '*|*' tap '*|*' tailscale '*) kind=VPN;; esac
    printf 'IP %s %s %s %s %s\n' "$nic" "$cidr" "$up" "$mtu" "$kind"
done
echo END
