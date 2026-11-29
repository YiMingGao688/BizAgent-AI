# IAM 数据结构

Flyway V1 创建 8 张业务表。V2 在 `local` 配置中加入两套模拟租户、角色和店铺。本地启动器通过忽略文件注入测试口令，应用首次启动时将其转为 BCrypt 散列。 [表结构迁移](../../backend/bizagent-bootstrap/src/main/resources/db/migration/V1__iam_schema.sql) · [本机种子迁移](../../backend/bizagent-bootstrap/src/main/resources/db/local/V2__local_reference_fixtures.sql)

```mermaid
erDiagram
    sys_tenant ||--o{ sys_role : "拥有租户角色"
    sys_tenant ||--o{ biz_shop : "拥有店铺"
    sys_user ||--o{ sys_user_role : "获得租户角色"
    sys_tenant ||--o{ sys_tenant_member : "管理租户成员"
    sys_user ||--o{ sys_tenant_member : "登记租户状态"
    sys_role ||--o{ sys_user_role : "按租户绑定"
    sys_role ||--o{ sys_role_permission : "授予权限"
    sys_permission ||--o{ sys_role_permission : "关联角色"
    sys_user ||--o{ sys_user_shop : "获得店铺授权"
    biz_shop ||--o{ sys_user_shop : "按租户绑定"

    sys_tenant {
        bigint id PK
        string code UK
        string name
        boolean enabled
    }
    sys_user {
        bigint id PK
        string username UK
        string display_name
        string password_hash
        boolean enabled
        int auth_version
        timestamp created_at
        timestamp updated_at
    }
    sys_role {
        bigint id PK
        bigint tenant_id FK
        string code
        string name
    }
    sys_tenant_member {
        bigint tenant_id PK, FK
        bigint user_id PK, FK
        boolean enabled
        int revision
    }
    sys_permission {
        bigint id PK
        string code UK
        string name
    }
    sys_user_role {
        bigint user_id PK "引用全局账号"
        bigint tenant_id PK "参与角色复合外键"
        bigint role_id PK "参与角色复合外键"
    }
    sys_role_permission {
        bigint role_id PK "引用租户角色"
        bigint permission_id PK "引用权限字典"
    }
    biz_shop {
        bigint id PK
        bigint tenant_id FK
        string code
        string name
        boolean enabled
    }
    sys_user_shop {
        bigint user_id PK "引用全局账号"
        bigint tenant_id PK "参与店铺复合外键"
        bigint shop_id PK "参与店铺复合外键"
    }
```

| 表 | 字段与约束 |
| --- | --- |
| `sys_tenant` | `id` 是租户主键。`code` 全局唯一。`name` 与 `enabled` 控制显示和可选状态。 |
| `sys_user` | `username` 规范化后全局唯一。`display_name` 用于工具栏。`password_hash` 只保存 BCrypt 散列。`enabled` 参与每次会话复核。改变账号启用状态或密码时同步递增 `auth_version`。`created_at`、`updated_at` 由数据库维护。 |
| `sys_role` | `tenant_id` 引用所属租户。`(tenant_id, code)` 唯一。`(tenant_id, id)` 供角色绑定引用。 |
| `sys_permission` | `code` 是全局唯一权限码。`name` 是显示说明。`shop:read` 与 `dashboard:read` 分别控制店铺选择和工作台，V14 增加 `iam:manage` 管理租户账号。 |
| `sys_user_role` | `(user_id, tenant_id, role_id)` 为主键。从同一租户查本人角色和成员资格。角色复合外键要求租户与角色一致。 |
| `sys_tenant_member` | V14 新增 `(tenant_id, user_id)` 主键。当前租户管理账号启停、预置角色和店铺时按 `revision` 原子更新，禁止跨租户维护。 |
| `sys_role_permission` | `(role_id, permission_id)` 为主键。由角色加载当前权限，权限 ID 有反向查找索引。 |
| `biz_shop` | `tenant_id` 是权威归属。`(tenant_id, code)` 唯一，允许不同租户有同名店号。`(tenant_id, id)` 支持复合外键。 |
| `sys_user_shop` | `(user_id, tenant_id, shop_id)` 为主键。从当前租户查本人显式店铺授权。店铺复合外键要求租户与店铺一致。 |

全局账号可通过角色绑定加入多个租户。工作台从服务端 Session 得到当前租户和店铺，每次请求重新读取账号状态、角色权限及显式店铺授权。页面选择的编号必须经过授权核验才能写入 Session。
