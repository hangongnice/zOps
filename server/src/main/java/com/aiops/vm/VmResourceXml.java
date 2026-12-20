package com.aiops.vm;

import com.aiops.common.BizException;
import com.aiops.managed.ManagedArgs;
import org.w3c.dom.Element;
import org.xml.sax.helpers.DefaultHandler;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPathFactory;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

final class VmResourceXml {

    static final String NETWORK_METADATA_URI = "urn:opsmind:network";

    private VmResourceXml() {}

    static String encode(String xml) {
        return Base64.getEncoder().encodeToString(xml.getBytes(StandardCharsets.UTF_8));
    }

    static String escape(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            .replace("'", "&apos;").replace("\"", "&quot;");
    }

    static Element read(String encoded) {
        if (encoded == null || encoded.isBlank()) return null;
        try {
            var factory = DocumentBuilderFactory.newDefaultInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setNamespaceAware(true);
            var builder = factory.newDocumentBuilder();
            builder.setErrorHandler(new DefaultHandler());
            return builder.parse(new ByteArrayInputStream(Base64.getDecoder().decode(encoded))).getDocumentElement();
        } catch (Exception e) {
            return null;
        }
    }

    static String value(Element root, String path) {
        if (root == null) return "";
        try {
            return XPathFactory.newDefaultInstance().newXPath().evaluate(path, root);
        } catch (javax.xml.xpath.XPathExpressionException e) {
            throw new IllegalArgumentException(path, e);
        }
    }

    static String networkDescription(Element root) {
        String element = "metadata/*[local-name()='description' and namespace-uri()='" + NETWORK_METADATA_URI + "']";
        if ("true".equals(value(root, "boolean(" + element + ")"))) return value(root, element);
        return value(root, "description");
    }

    static String networkBody(VmService.CreateNetworkRequest request) {
        return switch (ManagedArgs.oneOf(request.type(), "网络类型", "nat", "bridge", "macvtap")) {
            case "bridge" -> "<forward mode='bridge'/><bridge name='" + device(request.device()) + "'/>";
            case "macvtap" -> "<forward mode='bridge'><interface dev='" + device(request.device()) + "'/></forward>";
            default -> natBody(request);
        };
    }

    private static String device(String device) {
        if (device == null || !device.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,14}")) {
            throw new BizException(400, "请输入目标主机上已有的网桥或物理网卡名称");
        }
        return device;
    }

    private static String natBody(VmService.CreateNetworkRequest request) {
        String cidr = request.cidr() == null ? "" : request.cidr().trim();
        String[] parts = cidr.split("/", -1);
        if (parts.length != 2 || !parts[1].matches("[1-9]|[12][0-9]|30")) {
            throw new BizException(400, "网络 CIDR 须为 IPv4 网段，前缀长度为 1–30");
        }
        int prefix = Integer.parseInt(parts[1]);
        long mask = (0xffffffffL << (32 - prefix)) & 0xffffffffL;
        long subnet = ipv4(parts[0], "网络 CIDR");
        long broadcast = subnet | (0xffffffffL ^ mask);
        if ((subnet & mask) != subnet) throw new BizException(400, "CIDR 须填写网段地址");
        String gatewayText = text(request.gateway());
        String startText = text(request.dhcpStart());
        String endText = text(request.dhcpEnd());
        long gateway = ipv4(gatewayText, "网关");
        long start = ipv4(startText, "DHCP 起始地址");
        long end = ipv4(endText, "DHCP 结束地址");
        if (gateway <= subnet || gateway >= broadcast || start <= subnet || end >= broadcast || start > end) {
            throw new BizException(400, "网关和 DHCP 地址必须是网段内可用地址，起始地址不能大于结束地址");
        }
        if (gateway >= start && gateway <= end) throw new BizException(400, "DHCP 地址段不能包含网关");
        return "<forward mode='nat'/><ip address='" + gatewayText + "' prefix='" + prefix + "'>"
            + "<dhcp><range start='" + startText + "' end='" + endText + "'/></dhcp></ip>";
    }

    private static String text(String value) {
        return value == null ? "" : value.trim();
    }

    private static long ipv4(String address, String label) {
        String[] octets = address.split("\\.", -1);
        if (octets.length != 4) throw new BizException(400, label + "必须是 IPv4 地址");
        long number = 0;
        for (String octet : octets) {
            if (!octet.matches("0|[1-9][0-9]{0,2}") || Integer.parseInt(octet) > 255) {
                throw new BizException(400, label + "必须是 IPv4 地址");
            }
            number = number * 256 + Integer.parseInt(octet);
        }
        return number;
    }

    static String cidr(String address, String prefix, String netmask) {
        try {
            long mask = netmask.isEmpty()
                ? (prefix.equals("0") ? 0 : (0xffffffffL << (32 - Integer.parseInt(prefix))) & 0xffffffffL)
                : ipv4(netmask, "掩码");
            long network = ipv4(address, "网关") & mask;
            return "%d.%d.%d.%d/%d".formatted(network >> 24, (network >> 16) & 255,
                (network >> 8) & 255, network & 255, Long.bitCount(mask));
        } catch (IllegalArgumentException | BizException e) {
            return "";
        }
    }
}
