# 部署到服务器

这个目录里的文件配合 `bin/` + `lib/`（Gradle `installDist` 的产物）使用。
目标是 Ubuntu 22.04 / 24.04，其它发行版把包名换掉即可。

## 1. 服务器装什么

```bash
sudo apt update
sudo apt install -y openjdk-21-jre-headless postgresql nginx
```

> 只跑不改代码的话装 **JRE** 就够了；要在服务器上编译则换成 `openjdk-21-jdk`。

## 2. 建数据库和账号

```bash
sudo -u postgres psql
```

```sql
CREATE ROLE campus LOGIN PASSWORD '换成强密码';
CREATE DATABASE campus_club OWNER campus;
\c campus_club
-- 应用首次启动会自动建表，不需要手动执行 DDL
```

## 3. 上传并解压

```bash
sudo useradd --system --home /opt/campus-club-app --shell /usr/sbin/nologin campus
sudo mkdir -p /opt/campus-club-app /etc/campus-club /var/lib/campus-club
sudo tar -xzf campus-club-app-server-*.tar.gz -C /opt/campus-club-app --strip-components=1
sudo chown -R campus:campus /opt/campus-club-app /var/lib/campus-club
sudo chmod 750 /opt/campus-club-app/bin/campus-club-app
```

## 4. 配置环境变量

```bash
sudo cp /opt/campus-club-app/deploy/app.env.example /etc/campus-club/app.env
sudo nano /etc/campus-club/app.env     # 改 DB_PASSWORD 等
sudo chmod 600 /etc/campus-club/app.env
sudo chown root:campus /etc/campus-club/app.env
```

使用管理员工作台时，在现有 `app.env` 增加 `APP_ADMIN_PASSWORD`（至少 12 位），首次重启会创建账号。账号名默认是 `admin`，可用 `APP_ADMIN_USERNAME` 指定。创建后可以从环境文件移除该密码变量，后续登录继续使用创建时的密码。升级已有实例时保留原数据库和 `APP_DATA_DIR`，启动会自动补齐管理员功能使用的字段及操作记录表。

## 5. 注册 systemd 服务

```bash
sudo cp /opt/campus-club-app/deploy/campus-club.service /etc/systemd/system/
sudo systemctl daemon-reload
sudo systemctl enable --now campus-club
sudo systemctl status campus-club --no-pager
sudo journalctl -u campus-club -f
```

看到 `Campus club app started: http://localhost:8080` 就说明起来了。

## 6. Nginx 反向代理 + HTTPS

```bash
sudo cp /opt/campus-club-app/deploy/nginx.conf /etc/nginx/sites-available/campus-club
sudo ln -s /etc/nginx/sites-available/campus-club /etc/nginx/sites-enabled/
sudo nano /etc/nginx/sites-available/campus-club   # 改 server_name
sudo nginx -t && sudo systemctl reload nginx

# 证书（需要域名已解析到这台机器）
sudo apt install -y certbot python3-certbot-nginx
sudo certbot --nginx -d your-domain.example.com
```

**`proxy_set_header Host $host` 不要删**：活动二维码里的地址取自请求的 Host，
删掉后二维码会指向 `127.0.0.1:8080`，手机扫了打不开。

## 7. 验证

```bash
curl -I http://127.0.0.1:8080/activities        # 应返回 200
curl -I https://your-domain.example.com/activities
```

浏览器走一遍：登录 → 报名 → 组织者看名单 → 教师审核。
也可以把 `tools/smoke-test.ps1` 的 `APP_BASE` 指到线上地址跑一遍 50 项检查。

## 8. 数据：迁移或导入

**从本地 PostgreSQL 迁移（推荐）**

```bash
# 本地
pg_dump -h 127.0.0.1 -p 5433 -U postgres -d campus_club -Fc -f campus_club.dump
# 服务器
sudo -u postgres pg_restore -d campus_club --clean --if-exists campus_club.dump
```

**从 CSV 首次导入**

把 `users.csv` / `activities.csv` / `registrations.csv` 放到 `APP_DATA_DIR`（如 `/var/lib/campus-club`），
确保数据库是空的（`DROP SCHEMA public CASCADE; CREATE SCHEMA public;`），启动后自动导入。
导入完成后这些 CSV 就不再被读取，数据库是唯一事实来源。

## 9. 备份与升级

```bash
# 每天备份（加到 crontab）
sudo -u postgres pg_dump -d campus_club -Fc | gzip > /var/backups/campus-club-$(date +%F).dump.gz

# 升级：替换 bin/ 和 lib/，重启
sudo systemctl stop campus-club
sudo tar -xzf campus-club-app-server-NEW.tar.gz -C /opt/campus-club-app --strip-components=1
sudo chown -R campus:campus /opt/campus-club-app
sudo systemctl start campus-club
```

## 10. 上线前检查

- [ ] `DB_PASSWORD` 已改，`/etc/campus-club/app.env` 权限 600
- [ ] 应用用非 root 的 `campus` 用户运行
- [ ] 只开放 22 / 80 / 443，8080 不对外
- [ ] HTTPS 生效，二维码用域名访问
- [ ] `APP_DATA_DIR` 可写（头像）
- [ ] 配了 `pg_dump` 定时备份
- [ ] 密码仍是明文——课程演示可接受，正式上线前换 BCrypt
