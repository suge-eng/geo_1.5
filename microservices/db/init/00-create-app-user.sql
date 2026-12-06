-- 初始化应用数据库账号（仅首次创建数据卷时执行）
CREATE USER IF NOT EXISTS 'geo'@'%' IDENTIFIED BY 'geo123';
GRANT ALL PRIVILEGES ON geo_backend.* TO 'geo'@'%';
FLUSH PRIVILEGES;
