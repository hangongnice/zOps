-- 修正旧初始化脚本写入的默认品牌；保留自定义名称、图标和上传图片。
-- 执行后重启应用，使系统配置缓存重新加载。可重复执行。
SET @legacy_brand = (
    SELECT COUNT(CASE WHEN
        (config_key = 'system.name' AND config_value = '智能运维平台') OR
        (config_key = 'system.short_name' AND config_value = 'AIOps') OR
        (config_key = 'system.logo_emoji' AND config_value = '◆') THEN 1 END) = 3
    AND COUNT(CASE WHEN
        (config_key = 'system.logo_type' AND config_value = 'image') OR
        (config_key = 'system.logo_file' AND COALESCE(config_value, '') <> '') THEN 1 END) = 0
    FROM sys_config
);

UPDATE sys_config SET config_value = CASE config_key
    WHEN 'system.name' THEN 'zOps · 智维 AI 服务器运维平台'
    WHEN 'system.short_name' THEN '智维'
    WHEN 'system.logo_emoji' THEN ''
END, updated_at = NOW()
WHERE @legacy_brand AND config_key IN ('system.name', 'system.short_name', 'system.logo_emoji');
