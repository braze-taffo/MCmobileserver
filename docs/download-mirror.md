# 应用内下载镜像

应用访问 `https://114.66.37.16/mc-mirror/v1/`。国内 Nginx 在缓存未命中时通过 HTTPS 请求 SERVER203，SERVER203 再访问项目所用的公开上游。国内缓存为同一 URL 合并并发回源，版本化文件缓存 7 天，版本列表和搜索结果缓存 2 分钟。缓存上限为 8 GiB，空闲条目 14 天后清理。

镜像覆盖应用发起的核心版本查询、核心及安装器 JAR、Java 8/17 和 Modrinth 文件下载。下载失败或文件校验失败时会重试原始地址。Forge／NeoForge 安装器运行时自行下载的依赖仍由安装器处理。

## 两台服务器

- SERVER203 将 [origin.go](../tools/download-mirror/origin.go) 编译到 `/opt/mcmobile-download-mirror/origin`，通过 [origin.service](../tools/download-mirror/origin.service) 启动。在 `tellev.click` 的现有 HTTPS server 块内包含 [origin.nginx](../tools/download-mirror/origin.nginx)。该路径允许国内机 IP 和本地访问，原始上游 URL 由服务端白名单决定。
- 国内机在 Nginx 的 `http` 作用域加载 [edge-cache.nginx](../tools/download-mirror/edge-cache.nginx)，用 [edge-site.nginx](../tools/download-mirror/edge-site.nginx) 监听环回端口 18492。缓存目录为 `/var/cache/nginx/mcmobile`，由 Nginx 用户读写。
- 国内机 Caddy 使用 [edge.caddy](../tools/download-mirror/edge.caddy) 和 [edge-tls.service](../tools/download-mirror/edge-tls.service) 对外监听 TCP 443。配置放在 `/opt/mcmobile-download-mirror`，systemd 单元名为 `mcmobile-download-tls.service`。

公网 443 的证书签发验证连接被重置，因此 Caddy 使用专用 CA 并自动续签服务端证书。APK 只在访问 `114.66.37.16` 时信任仓库里的 [公开根证书](../app/src/main/res/raw/download_mirror_ca.pem)。Caddy 的 CA 状态保存在 `/var/lib/mcmobile-edge-tls`。重装或迁移时需恢复这份受限状态目录，确保已安装的 APK 继续信任镜像。

## 验证

~~~bash
curl --cacert app/src/main/res/raw/download_mirror_ca.pem \
  -sS -D - -o /dev/null \
  https://114.66.37.16/mc-mirror/v1/piston-meta.mojang.com/mc/game/version_manifest_v2.json
~~~

两次执行上面的请求。首次回源响应显示 `X-Mirror-Cache: MISS`，命中显示 `X-Mirror-Cache: HIT`。文件下载命中缓存后带 `Range` 发请求会收到 `206 Partial Content`。国内 Nginx 在 `/var/log/nginx/mcmobile-download.log` 记录响应状态、发送字节、缓存状态和耗时。
