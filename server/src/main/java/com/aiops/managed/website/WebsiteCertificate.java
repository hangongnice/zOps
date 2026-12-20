package com.aiops.managed.website;

import com.aiops.common.BizException;
import com.aiops.managed.ManagedArgs;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

final class WebsiteCertificate {
    record Import(String certificate, String privateKey) {}
    record Info(String subject, String issuer, String notBefore, String notAfter, List<String> domains,
                String fingerprint, boolean selfSigned, String pem) {}

    static X509Certificate parse(String pem) {
        if (pem == null || pem.length() > 131072 || !pem.stripLeading().startsWith("-----BEGIN CERTIFICATE-----"))
            throw new BizException(400, "请提供 PEM 证书或完整证书链，最大 128 KB");
        try {
            return (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(pem.getBytes(StandardCharsets.US_ASCII)));
        } catch (Exception e) { throw new BizException(400, "无法解析 PEM 证书"); }
    }
    static List<String> domains(X509Certificate cert) {
        try {
            var sans = cert.getSubjectAlternativeNames();
            return sans == null ? List.of() : sans.stream().filter(s -> Integer.valueOf(2).equals(s.get(0)))
                .map(s -> s.get(1).toString().toLowerCase(Locale.ROOT)).toList();
        } catch (Exception e) { throw new BizException(400, "无法读取证书域名"); }
    }
    static Info info(String pem) {
        X509Certificate cert = parse(pem);
        boolean selfSigned = false;
        try { cert.verify(cert.getPublicKey()); selfSigned = cert.getSubjectX500Principal().equals(cert.getIssuerX500Principal()); }
        catch (Exception ignored) { }
        try {
            return new Info(cert.getSubjectX500Principal().getName(), cert.getIssuerX500Principal().getName(),
                cert.getNotBefore().toInstant().toString(), cert.getNotAfter().toInstant().toString(), domains(cert),
                HexFormat.ofDelimiter(":").formatHex(MessageDigest.getInstance("SHA-256").digest(cert.getEncoded())), selfSigned, pem);
        } catch (Exception e) { throw new BizException(400, "无法读取证书信息"); }
    }
    static void validate(Import input, List<String> expectedDomains) {
        if (input == null) throw new BizException(400, "请提供证书和私钥");
        X509Certificate cert = parse(input.certificate());
        try { cert.checkValidity(); } catch (Exception e) { throw new BizException(400, "证书尚未生效或已过期"); }
        String key = input.privateKey();
        if (key == null || key.length() > 65536 || !key.matches("(?s)\\s*-----BEGIN (?:RSA |EC )?PRIVATE KEY-----.*"))
            throw new BizException(400, "请提供未加密的 PEM 私钥，最大 64 KB");
        List<String> names = domains(cert);
        for (String domain : expectedDomains) {
            if (names.stream().noneMatch(name -> covers(name, domain.toLowerCase(Locale.ROOT))))
                throw new BizException(400, "证书未覆盖站点域名：" + domain);
        }
    }
    static boolean covers(String name, String domain) {
        if (name.equals(domain)) return true;
        if (!name.startsWith("*.") || domain.startsWith("*.")) return false;
        int dot = domain.indexOf('.');
        return dot > 0 && domain.substring(dot).equals(name.substring(1));
    }
    private static String encoded(String text) { return ManagedArgs.quote(Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8))); }

    /** 同一站点锁中暂存、校验公私钥、备份三份文件；任一步失败恢复证书、私钥和配置。 */
    static String script(String site, String path, String config, String nginxTest, List<String> domains, Import input) {
        String dir = WebsiteConfig.sslDir(site);
        StringBuilder s = new StringBuilder("set -eu\numask 077\n");
        s.append("path=").append(ManagedArgs.quote(path)).append("\ndir=").append(ManagedArgs.quote(dir)).append("\n")
            .append("exec 9>/etc/nginx/conf.d/.opsmind-site-write.lock; flock -x 9\n")
            .append("for p in /etc/nginx /etc/nginx/conf.d /etc/nginx/ssl \"$dir\" \"$path\" \"$dir/cert.pem\" \"$dir/key.pem\"; do [ ! -L \"$p\" ] || { echo '拒绝写入符号链接' >&2; exit 1; }; done\n")
            .append("[ -f \"$path\" ] || exit 1\n")
            .append(nginxTest).append("\n")
            .append("mkdir -p -- \"$dir\"; chmod 700 \"$dir\"\n")
            .append("work=$(mktemp -d \"$dir/.certificate.XXXXXXXX\"); changed=0; committed=0\n")
            .append("cleanup() {\n rc=$?; trap - EXIT; set +e\n if [ \"$changed\" = 1 ] && [ \"$committed\" = 0 ]; then\n")
            .append("  failed=0; cp -p -- \"$work/old.conf\" \"$path\" || failed=1\n")
            .append("  for f in cert.pem key.pem; do if [ -f \"$work/old.$f\" ]; then cp -p -- \"$work/old.$f\" \"$dir/$f\" || failed=1; else rm -f -- \"$dir/$f\" || failed=1; fi; done\n")
            .append("  if [ \"$failed\" = 1 ]; then echo \"恢复失败，备份保存在 $work\" >&2; exit 1; fi\n fi\n")
            .append(" rm -f -- \"$work\"/*; rmdir -- \"$work\"; exit \"$rc\"\n}\ntrap cleanup EXIT\n")
            .append("cp -p -- \"$path\" \"$work/old.conf\"\n")
            .append("for f in cert.pem key.pem; do if [ -f \"$dir/$f\" ]; then cp -p -- \"$dir/$f\" \"$work/old.$f\"; fi; done\n")
            .append("printf '%s' ").append(encoded(config)).append(" | base64 -d > \"$work/new.conf\"\n");
        if (input == null) {
            String cn = domains.get(0).replaceFirst("^\\*\\.", "");
            String san = String.join(",", domains.stream().map(d -> "DNS:" + d).toList());
            s.append("openssl req -x509 -newkey rsa:2048 -sha256 -nodes -days 365 -keyout \"$work/key.pem\" -out \"$work/cert.pem\" -subj ")
                .append(ManagedArgs.quote("/CN=" + cn)).append(" -addext ").append(ManagedArgs.quote("subjectAltName=" + san)).append("\n");
        } else {
            s.append("printf '%s' ").append(encoded(input.certificate())).append(" | base64 -d > \"$work/cert.pem\"\n")
                .append("printf '%s' ").append(encoded(input.privateKey())).append(" | base64 -d > \"$work/key.pem\"\n");
        }
        s.append("openssl x509 -in \"$work/cert.pem\" -noout -checkend 0\n")
            .append("openssl x509 -in \"$work/cert.pem\" -pubkey -noout > \"$work/cert.pub\"\n")
            .append("openssl pkey -in \"$work/key.pem\" -passin pass: -pubout > \"$work/key.pub\" 2>/dev/null || { echo '私钥格式不正确或已加密' >&2; exit 1; }\n")
            .append("cmp -s \"$work/cert.pub\" \"$work/key.pub\" || { echo '证书与私钥不匹配' >&2; exit 1; }\n")
            .append("chmod 600 \"$work/key.pem\"; chmod 644 \"$work/cert.pem\" \"$work/new.conf\"\nchanged=1\n")
            .append("mv -f -- \"$work/key.pem\" \"$dir/key.pem\"; mv -f -- \"$work/cert.pem\" \"$dir/cert.pem\"; mv -f -- \"$work/new.conf\" \"$path\"\n")
            .append(nginxTest).append("\ncommitted=1\necho '@@OK'\n");
        return s.toString();
    }
}
