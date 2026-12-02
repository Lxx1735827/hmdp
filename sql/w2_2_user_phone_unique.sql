-- W2-2 并发注册兜底：同一手机号由 tb_user_phone 的分片键 phone 路由，
-- 因此每个物理表需要把 phone 索引升级为唯一索引。
--
-- 执行前先检查重复数据；存在重复手机号时 ALTER TABLE 会失败，
-- 需要先完成数据清理或合并，不能直接忽略错误继续上线。

ALTER TABLE hmdp_0.tb_user_phone_0
    DROP INDEX phone_idx,
    ADD UNIQUE KEY uniq_key_phone (phone);

ALTER TABLE hmdp_0.tb_user_phone_1
    DROP INDEX phone_idx,
    ADD UNIQUE KEY uniq_key_phone (phone);

ALTER TABLE hmdp_1.tb_user_phone_0
    DROP INDEX phone_idx,
    ADD UNIQUE KEY uniq_key_phone (phone);

ALTER TABLE hmdp_1.tb_user_phone_1
    DROP INDEX phone_idx,
    ADD UNIQUE KEY uniq_key_phone (phone);
