package com.aiops.k8s;

import com.aiops.common.BizException;

import java.util.*;

/** Conservative OCI references: an explicit version tag or a full sha256 digest is mandatory. */
final class KubeImages {
    private KubeImages() {}

    static boolean valid(String image) {
        if (image == null || image.length() > 512 || !image.equals(image.strip())) return false;
        String repository;
        if (image.contains("@")) {
            if (!image.matches("[^@]+@sha256:[a-f0-9]{64}")) return false;
            repository = image.substring(0, image.indexOf('@'));
        } else {
            int colon = image.lastIndexOf(':');
            if (colon <= image.lastIndexOf('/')) return false;
            String tag = image.substring(colon + 1);
            if (!tag.matches("[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}") || tag.equalsIgnoreCase("latest"))
                return false;
            repository = image.substring(0, colon);
        }
        String[] parts = repository.split("/", -1);
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i];
            if (i == 0 && parts.length > 1 && (part.contains(".") || part.contains(":"))) {
                if (!part.matches("[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?(?::[0-9]{1,5})?")) return false;
                if (part.contains(":")) {
                    int port = Integer.parseInt(part.substring(part.indexOf(':') + 1));
                    if (port < 1 || port > 65535) return false;
                }
            } else if (!part.matches("[a-z0-9]+(?:[._-][a-z0-9]+)*")) return false;
        }
        return true;
    }

    static List<String> validate(List<String> images) {
        if (images == null) return List.of();
        if (images.size() > 32
                || images.stream().anyMatch(x -> !valid(x))
                || new HashSet<>(images).size() != images.size())
            throw new BizException(400, "每个命名空间最多32个不重复镜像，须使用带明确标签或完整sha256摘要的镜像引用，禁止latest或无版本镜像");
        return List.copyOf(images);
    }
}
