# Norvel 中央中继

设备与客户端都主动连接中继。中继认证连接凭据，将同一路由的两个端点接在一起。端点继续使用设备证书完成内层 HTTPS 握手，配对、授权、撤销和记忆操作沿用原设备接口。

## 本机运行

在 `server/` 或本目录执行 `cargo build --release --package norvel-relay`（同时生成 `norvel-relay` 与 `norvel-relay-init` 二进制）。准备中继的 TLS 证书和私钥、每台设备的一枚随机设备凭据，以及每个允许访问该设备的客户端各自的一枚随机凭据。每枚凭据使用 32 个密码学随机字节，编码为无填充 Base64URL。对这 43 个 ASCII 字符计算 SHA-256，小写十六进制摘要写入服务端配置。不同设备与角色的凭据必须唯一。

```json
[{"device_sha256":"<设备接入凭据的摘要>","client_sha256":["<客户端接入凭据的摘要>"]}]
```

```sh
cargo run --manifest-path ../Cargo.toml --package norvel-relay --bin norvel-relay -- \
  --routes /path/to/routes.json --cert /path/to/relay-cert.pem --key /path/to/relay-key.pem
```

在同一条命令末尾加上 `--check`（或 `-check`），可在服务运行期间预检候选文件。预检检查路由格式、摘要唯一性、证书与私钥是否匹配，以及证书链中每张证书当前是否在有效期内。成功返回 0，失败返回非零。

轮换证书时，用 `--check-origin` 传入设备和客户端实际配置的 HTTPS 地址。每个地址传一次；这个选项会直接进入预检模式。预检取地址中的域名或 IP，与服务端叶证书的 SAN 核对。错误消息按参数顺序指出第几个地址失败。网络可达性和客户端信任链仍需在连接时验证。

默认只监听 `127.0.0.1:8444`。运行时配置由启动参数或环境变量指定（默认最大并发连接 `--max-conns` / `NORVEL_RELAY_MAX_CONNS` 为 `4096`，支持 `--offer-ttl`、`--request-ttl`、`--log-format json|compact`，以及 `SIGTERM`/`SIGINT` 优雅停机排空）；更新路由后重新启动按新摘要表接入，服务端无业务数据库。

## 生成首条路由

在管理员电脑的 `server/relay` 目录运行以下命令。将示例设备 IP 换成设备公开叶证书中的私网 IPv4 地址，将中继地址换成设备和客户端都能访问的 HTTPS 地址。中继使用系统信任的证书时可直接运行；使用私有证书时，追加 `-relay-cert /path/to/relay-leaf.pem`。证书参数均接受单张公开叶证书。设备和中继的 TLS 私钥分别保留在各自端点。

```sh
mkdir -p -m 700 "$HOME/.config/norvel-relay"
cargo run --manifest-path ../Cargo.toml --package norvel-relay --bin norvel-relay-init -- \
  --out "$HOME/.config/norvel-relay" \
  --name '家里的 Norvel' --device-ip 192.0.2.8 \
  --device-cert /path/to/device-leaf.pem \
  --relay-origin https://relay.example.org:8444
```

中继使用 IPv6 字面地址时，保留 HTTPS 地址中的方括号，例如 `-relay-origin 'https://[2001:db8::10]:8444'`。请换成实际地址，并确认证书的 IP SAN 包含该地址。设备的 `-device-ip` 仍填写与设备证书匹配的私网 IPv4 地址。

命令成功后只打印新目录路径。每次运行都会生成新的设备与客户端凭据。通过可信渠道，将同一次运行的文件分别交给对应端点。

| 文件 | 接收方与用途 |
| --- | --- |
| `server/routes.json` | 中继管理员。作为首条路由的摘要表，NAS 容器读取 `config/routes.json`。已有路由时，将新条目追加到原表并保留其他条目，再重启中继。 |
| `device/relay.properties`、可选的 `device/relay-ca.pem` | Android 设备持有人。放入开发版设备的 `no_backup/pairing/`，与设备原有身份配置配合使用。 |
| `client/remote.json` | 此 Android 客户端的使用者。在「导入中央服务器连接配置」中导入，然后与设备持有人核对配对数字。 |

管理员电脑上的输出目录仅所有者可访问，文件模式为 `0600`。部署到容器的文件权限按下节配置。

## NAS Docker 离线构建包

在有 Rust 工具链与本地依赖缓存的开发机上，进入 `server/relay` 后按 NAS 的 CPU 架构打包。已记录的这台 NAS 是 x86_64，对应 `amd64`。ARM64 主机使用 `arm64`。

```sh
mkdir -p dist
./package-nas.sh amd64 > dist/norvel-relay-amd64.tar.gz
```

在 NAS 上解压到专用目录。包内有 Rust 源码、`vendor/` 离线依赖包、`.cargo/config.toml`、`Dockerfile`、`Compose` 配置和构建上下文白名单。Docker 多阶段镜像可在 NAS 离线状态直接编译生成最小化非特权镜像。请在解压目录下新建 `config/`，仅放入以下三个文件。容器进程使用 UID 和 GID 65532，需要对该目录有遍历权限，对三个文件有读取权限。可将目录和文件的属组设为 65532，目录模式设为 0750，文件设为 0640。

| 文件 | 内容 |
| --- | --- |
| `config/routes.json` | 上文的设备与客户端接入凭据摘要表 |
| `config/relay-cert.pem` | 中继 HTTPS 证书链，叶证书 SAN 应覆盖两端配置中使用的主机名或 IP |
| `config/relay-key.pem` | 与中继证书对应的私钥 |

在解压目录执行以下命令。默认端口只绑定 NAS 回环地址，适用于本机验收。

```sh
docker compose up -d --build
docker compose ps
```

需要从家庭网络接入时，可在同一目录的 `.env` 写入 `RELAY_BIND_IP=192.0.2.10`，再执行 `docker compose up -d` 重新应用端口配置。宿主端口默认 8444，可用 `RELAY_PORT` 调整。设备端的 `origin` 和客户端的 `relay_origin` 需使用各自可达、且与中继证书匹配的 HTTPS 地址。修改证书或路由表后，在同一目录执行下列命令。将示例地址替换为两端实际使用的地址；两端相同时只传一次。临时容器使用中继的运行用户从相同挂载读取候选文件。仅在预检成功后重启现有服务，使新配置生效。

```sh
docker compose run --rm --no-deps relay \
  -check-origin 'https://relay.example.org:8444' \
  -check-origin 'https://[2001:db8::10]:8444' && docker compose restart relay
```

停止并移除本次容器和网络可用 `docker compose down`，配置文件保留在 NAS 目录中。

## Android 开发版设备

按原有步骤配置设备自己的 TLS 证书、私钥和局域网地址。在同一个应用私有目录 `no_backup/pairing/` 放置 `relay.properties`。其中 `origin` 是中继的 HTTPS 源，`token` 是这台设备的接入凭据。中继证书默认通过系统信任验证，私有测试 CA 可单独放入 `relay-ca.pem`。主机名必须与证书匹配。设备端私钥和中继私钥分别保管。

```properties
origin=https://relay.example.org:8444
token=<设备接入凭据>
```

设备只需远程接入时，在开发版主页点「通过中央服务器配对」。配置文件中的设备 IP 用于核对设备证书和内层 HTTPS 请求，可保留原地址；该地址无需分配在当前网卡上。需要同时接受局域网直连时，点「局域网开发测试」，再点「启用远程中继」。配置失败会显示提示，中继凭据被拒或证书校验明确失败时，设备会停止重试。核对配置后可重新开启配对。网络临时中断时，设备会在前台自动重连。离开前台或停止配对会关闭设备的等待连接和已建立的通道。 [配对配置](../../docs/verification/P0-03.md#真机复现) · [线路协议](../../protocols/RELAY_V1.md)
