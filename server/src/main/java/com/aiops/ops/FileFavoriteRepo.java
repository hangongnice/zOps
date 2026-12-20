package com.aiops.ops;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/** 文件收藏的数据库访问。所有查询都带 username，账号隔离由查询条件本身保证。 */
public interface FileFavoriteRepo extends JpaRepository<FileFavorite, Long> {

    List<FileFavorite> findByUsernameAndHostIdOrderByCreatedAtDesc(String username, Long hostId);

    Optional<FileFavorite> findByUsernameAndHostIdAndPath(String username, Long hostId, String path);
}
