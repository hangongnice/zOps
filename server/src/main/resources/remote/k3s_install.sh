# Bound values are supplied by the backend over SSH stdin.
set -eu
umask 077
export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
fail() { printf 'ERROR:%s\n' "$1" >&2; exit 1; }
unit=k3s
[ "$role" = SERVER ] || unit=k3s-agent
state=/var/lib/opsmind-k3s
marker=$state/install-id
# The backend binds the receipt to the frozen network plan. Older jobs keep the V121 format.
: "${receipt:?missing receipt}"
owned() { [ -f "$marker" ] && [ "$(cat "$marker")" = "$receipt" ]; }

if [ "$operation" = observe ]; then
    if ! owned; then echo UNOWNED
    elif systemctl is-active --quiet "$unit.service"; then echo ACTIVE
    elif systemctl is-failed --quiet "$unit.service"; then echo FAILED
    else echo PENDING; fi
    exit 0
fi

precheck() {
    [ "$(id -u)" = 0 ] || fail NEED_ROOT
    [ "$(uname -s)" = Linux ] && [ -d /run/systemd/system ] || fail NEED_SYSTEMD
    case "$(uname -m)" in x86_64|aarch64) ;; *) fail UNSUPPORTED_ARCH ;; esac
    for tool in curl sha256sum ip ss flock systemctl awk df mktemp install cmp getconf grep sed cat ln rm rmdir; do command -v "$tool" >/dev/null || fail MISSING_TOOL; done
    [ -d /sys/fs/cgroup ] || fail NEED_CGROUP
    ip -o -4 addr show | awk -v ip="$address" '{split($4,a,"/"); if(a[1]==ip)ok=1} END{exit !ok}' || fail WRONG_NODE_ADDRESS
    if [ -n "$nic" ]; then
        ip -o -4 addr show dev "$nic" scope global | awk -v ip="$address" '{split($4,a,"/"); if(a[1]==ip)ok=1} END{exit !ok}' || fail NETWORK_CHANGED
    fi
    if [ "$mode" = PUBLIC_WG ]; then
        [ -d /sys/module/wireguard ] || modinfo wireguard >/dev/null 2>&1 || fail WG_UNAVAILABLE
    fi
    cores=1; mem=470000
    if [ "$role" = SERVER ]; then cores=2; mem=1900000; fi
    [ "$(getconf _NPROCESSORS_ONLN)" -ge "$cores" ] || fail LOW_CPU
    awk -v m="$mem" '$1=="MemTotal:"{exit !($2>=m)}' /proc/meminfo || fail LOW_MEMORY
    [ "$(df -Pk /var/lib | awk 'END{print $4}')" -ge 1048576 ] || fail LOW_DISK
    # This template never owns kubeadm, RKE2 or the opposite K3s role, including on a later retry.
    for path in /etc/rancher/rke2 /etc/kubernetes /snap/microk8s /var/snap/microk8s; do
        [ ! -e "$path" ] && [ ! -L "$path" ] || fail EXISTING_INSTALL
    done
    other=k3s; [ "$unit" != k3s ] || other=k3s-agent
    for svc in "$other" kubelet rke2-server rke2-agent; do
        [ "$(systemctl show -p LoadState --value "$svc.service")" = not-found ] || fail EXISTING_INSTALL
    done
    if ! owned; then
        for tool in k3s kubeadm microk8s; do
            ! command -v "$tool" >/dev/null 2>&1 || fail EXISTING_INSTALL
        done
        for path in "$marker" /etc/rancher/k3s /var/lib/rancher/k3s /var/lib/kubelet /usr/local/bin/k3s /etc/systemd/system/k3s.service /etc/systemd/system/k3s-agent.service; do
            [ ! -e "$path" ] && [ ! -L "$path" ] || fail EXISTING_INSTALL
        done
        [ "$(systemctl show -p LoadState --value "$unit.service")" = not-found ] || fail EXISTING_INSTALL
        if [ "$mode" != LEGACY ]; then
            udp=8472
            [ "$mode" != PUBLIC_WG ] || udp=51820
            if ss -H -lnu | awk '{print $4}' | grep -Eq ":$udp$"; then fail UDP_BUSY; fi
        fi
        ports=':(10250)$'
        [ "$role" != SERVER ] || ports=':(6443|10250)$'
        if ss -H -lnt | awk '{print $4}' | grep -Eq "$ports"; then fail PORT_IN_USE; fi
    fi
    # Fixed official artifact only; no caller-supplied URL is probed here.
    artifact=k3s
    [ "$(uname -m)" != aarch64 ] || artifact=k3s-arm64
    curl --proto '=https' --proto-redir '=https' -fsSIL --connect-timeout 5 --max-time 12 \
        "https://github.com/k3s-io/k3s/releases/download/$version/$artifact" -o /dev/null || fail DOWNLOAD_NETWORK
}
if [ "$operation" = check ]; then precheck; echo OK; exit 0; fi
install -d -m 700 "$state"
exec 9>"$state/install.lock"; flock -n 9 || fail INSTALL_BUSY
precheck
tmp=$(mktemp -d "$state/stage.XXXXXXXX")
stage=
trap 'if [ -n "$stage" ]; then rm -f "$stage"; fi; rm -f "$tmp/bin" "$tmp/config" "$tmp/unit" "$tmp/old-unit" "$tmp/ca" "$tmp/receipt"; rmdir "$tmp" 2>/dev/null || true' EXIT
if [ "$role" = AGENT ]; then
    # The control plane CA digest was obtained on its fingerprint-verified SSH channel.
    curl --proto '=https' --connect-timeout 5 --max-time 12 -kfsS "$endpoint/cacerts" -o "$tmp/ca" || fail API_UNREACHABLE
    printf '%s  %s\n' "$ca_hash" "$tmp/ca" | sha256sum --check --status || fail CA_MISMATCH
    curl --proto '=https' --connect-timeout 5 --max-time 12 --cacert "$tmp/ca" -fsS "$endpoint/cacerts" -o /dev/null || fail API_TLS
fi
if ! owned; then
    printf '%s\n' "$receipt" > "$tmp/receipt"
    ln -T "$tmp/receipt" "$marker" || fail EXISTING_INSTALL
fi
# Publish fully written files atomically. A different installer may have created the target after precheck.
publish() {
    stage=$(mktemp "$3.opsmind.XXXXXXXX")
    install -m "$1" "$2" "$stage"
    ln -T "$stage" "$3" || fail CONFIG_CHANGED
    rm -f "$stage"; stage=
}
artifact=k3s; digest="$sha_amd"
if [ "$(uname -m)" = aarch64 ]; then artifact=k3s-arm64; digest="$sha_arm"; fi
if [ -e /usr/local/bin/k3s ]; then
    printf '%s  %s\n' "$digest" /usr/local/bin/k3s | sha256sum --check --status || fail BINARY_CHANGED
else
    curl --proto '=https' --proto-redir '=https' -fsSL --connect-timeout 10 --max-time 175 "https://github.com/k3s-io/k3s/releases/download/$version/$artifact" -o "$tmp/bin" || fail DOWNLOAD
    printf '%s  %s\n' "$digest" "$tmp/bin" | sha256sum --check --status || fail CHECKSUM
    publish 0755 "$tmp/bin" /usr/local/bin/k3s
fi
install -d -m 700 /etc/rancher/k3s
{
    printf 'node-name: "%s"\nnode-ip: "%s"\nnode-label:\n  - "opsmind.local/install-id=%s"\n' "$nodename" "$address" "$job"
    [ -z "$nic" ] || printf 'flannel-iface: "%s"\n' "$nic"
    if [ "$mode" = PUBLIC_WG ]; then
        printf 'node-external-ip: "%s"\n' "$external"
    fi
    if [ "$role" = SERVER ]; then
        if [ "$mode" = PUBLIC_WG ]; then
            printf 'flannel-backend: wireguard-native\nflannel-external-ip: true\ntls-san:\n  - "%s"\n' "$address"
            [ "$external" = "$address" ] || printf '  - "%s"\n' "$external"
            printf 'agent-token: "%s"\nwrite-kubeconfig-mode: "0600"\n' "$secret"
        else
            printf 'advertise-address: "%s"\ntls-san:\n  - "%s"\nagent-token: "%s"\nwrite-kubeconfig-mode: "0600"\n' "$address" "$address" "$secret"
        fi
        [ "$schedule" = true ] || printf 'node-taint:\n  - "node-role.kubernetes.io/control-plane=true:NoSchedule"\n'
    else
        printf 'server: "%s"\ntoken: "K10%s::node:%s"\n' "$endpoint" "$ca_hash" "$secret"
    fi
} > "$tmp/config"
action=server; [ "$role" = SERVER ] || action=agent
cat > "$tmp/unit" <<UNIT
[Unit]
Description=K3s ($unit, managed by OpsMind)
After=network-online.target
Wants=network-online.target
[Service]
Type=notify
ExecStart=/usr/local/bin/k3s $action
KillMode=process
Delegate=yes
Restart=always
RestartSec=5s
LimitNOFILE=1048576
TasksMax=infinity
TimeoutStartSec=0
[Install]
WantedBy=multi-user.target
UNIT
for item in config unit; do
    if [ "$item" = config ]; then dest=/etc/rancher/k3s/config.yaml; perm=600; else dest=/etc/systemd/system/$unit.service; perm=644; fi
    if [ -e "$dest" ] || [ -L "$dest" ]; then
        if ! cmp -s "$tmp/$item" "$dest"; then
            [ "$item" = unit ] || fail CONFIG_CHANGED
            # Accept a byte-for-byte copy of the unit generated by earlier versions.
            sed '/^TimeoutStartSec=0$/d' "$tmp/unit" > "$tmp/old-unit"
            cmp -s "$tmp/old-unit" "$dest" || fail CONFIG_CHANGED
        fi
    else
        publish "$perm" "$tmp/$item" "$dest"
    fi
done
systemctl daemon-reload && systemctl enable "$unit.service" && systemctl start --no-block "$unit.service" || fail SERVICE_START
printf 'STARTED\n'

