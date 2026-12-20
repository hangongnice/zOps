package com.aiops.ops;

import com.aiops.common.BizException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 文件备注与收藏夹。
 *
 * <p>两者都只是平台侧标签，不碰目标机：备注按主机共享（同一台机器一份运维约定），
 * 收藏按账号隔离（每个人的常用目录不同）。准入校验在控制器里做，
 * 本类只负责路径规则与增删改查。
 */
@Service
public class RemoteFileMarkService {

    private static final int MAX_REMARK = 255;
    private static final int MAX_NAME = 255;

    private final FileRemarkRepo remarks;
    private final FileFavoriteRepo favorites;

    public RemoteFileMarkService(FileRemarkRepo remarks, FileFavoriteRepo favorites) {
        this.remarks = remarks;
        this.favorites = favorites;
    }

    /** 某台主机的全部备注：path → remark。 */
    public Map<String, String> remarks(Long hostId) {
        Map<String, String> out = new LinkedHashMap<>();
        for (FileRemark row : remarks.findByHostIdOrderByPathAsc(hostId)) {
            out.put(row.getPath(), row.getRemark());
        }
        return out;
    }

    /**
     * 保存备注；备注为空即删除这条记录（幂等，没写过也不报错）。
     *
     * @return 归一化后的路径
     */
    @Transactional
    public String saveRemark(Long hostId, String rawPath, String remark, String operator) {
        String path = RemotePathPolicy.remarkPath(rawPath);
        String text = remark == null ? "" : remark.trim();
        if (text.isEmpty()) {
            remarks.deleteByHostIdAndPath(hostId, path);
            return path;
        }
        if (text.length() > MAX_REMARK) {
            throw new BizException(400, "备注过长（上限 " + MAX_REMARK + " 字）");
        }
        FileRemark row = remarks.findByHostIdAndPath(hostId, path).orElseGet(() -> {
            FileRemark fresh = new FileRemark();
            fresh.setHostId(hostId);
            fresh.setPath(path);
            return fresh;
        });
        row.setRemark(text);
        row.setUpdatedBy(operator);
        remarks.save(row);
        return path;
    }

    /** 当前账号在某台主机上的收藏，最近收藏的在前。 */
    public List<FileFavorite> favorites(String username, Long hostId) {
        return favorites.findByUsernameAndHostIdOrderByCreatedAtDesc(username, hostId);
    }

    /**
     * 收藏一个路径。同一个人重复收藏同一个路径时返回已有记录，不报错也不产生第二条。
     *
     * <p>展示名不填就用路径最后一段，收藏根目录时用 {@code /}。
     */
    @Transactional
    public FileFavorite addFavorite(String username, Long hostId, String rawPath, String name) {
        String path = RemotePathPolicy.favoritePath(rawPath);
        return favorites.findByUsernameAndHostIdAndPath(username, hostId, path)
            .orElseGet(() -> {
                FileFavorite row = new FileFavorite();
                row.setUsername(username);
                row.setHostId(hostId);
                row.setPath(path);
                row.setName(requireName(name, path));
                return favorites.save(row);
            });
    }

    /** 删除自己的收藏；不存在或不属于当前账号都按「不存在」处理，不暴露别人的记录。 */
    @Transactional
    public void removeFavorite(Long id, String username) {
        FileFavorite row = favorites.findById(id)
            .orElseThrow(() -> new BizException(404, "收藏不存在或已被删除"));
        if (!row.getUsername().equals(username)) {
            throw new BizException(404, "收藏不存在或已被删除");
        }
        favorites.delete(row);
    }

    private static String requireName(String name, String path) {
        String value = name == null ? "" : name.trim();
        if (value.isEmpty()) {
            int slash = path.lastIndexOf('/');
            value = slash < 0 ? path : path.substring(slash + 1);
            if (value.isEmpty()) {
                value = "/";
            }
        }
        if (value.length() > MAX_NAME) {
            throw new BizException(400, "名称过长（上限 " + MAX_NAME + " 字）");
        }
        return value;
    }
}
