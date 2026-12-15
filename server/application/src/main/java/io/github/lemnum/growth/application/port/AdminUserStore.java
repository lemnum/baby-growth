package io.github.lemnum.growth.application.port;

import io.github.lemnum.growth.application.model.Views.AdminOverviewView;
import io.github.lemnum.growth.application.model.Views.AdminUserDetailView;
import io.github.lemnum.growth.application.model.Views.AdminUserFamily;
import io.github.lemnum.growth.application.model.Views.AdminUserRow;
import java.util.List;
import java.util.Optional;

/**
 * 管理端用户读写的出站端口。
 *
 * <p>为什么不复用 {@link AuthStore}：那个端口是"我自己的账号"这条路径的，
 * 里面每个方法都假定 userId 就是本人。管理端要按条件翻别人的账号、要改状态、要换角色，
 * 混进去会让"谁能读到谁"变成调用方自觉遵守的约定——而权限边界不该靠自觉。
 *
 * <p>{@code lastAdmin} 与 {@code self} 在 SQL 里算，不在这里循环判断：列表一次取 20 行，
 * 每行再查一次"还有几个管理员"就是 20 次额外查询，而这条子查询本来可以只算一次。
 */
public interface AdminUserStore {

    /**
     * 概览数字。{@code sinceToday} 是"今天 0 点"的时间戳，由用例层用时钟算好传进来——
     * 存储层不该自己读时区，否则测试里冻结时钟也换不掉它。
     */
    AdminOverviewView overview(long sinceToday);

    /** 列表。{@code keyword} 同时匹配用户名、昵称与登录手机号；{@code status} 为空表示不过滤。 */
    List<AdminUserRow> list(String keyword, String status, int offset, int limit, long viewerId);

    /** 与 {@link #list} 同条件的总数，分页用。 */
    long count(String keyword, String status);

    Optional<AdminUserDetailView> find(long userId, long viewerId);

    /** 状态与注册时间：写审计的 before 用，也用来判"这次是不是真的变了"。 */
    Optional<String> findStatus(long userId);

    String findUsername(long userId);

    /**
     * 改账号状态。返回 false 表示没有这一行或状态本来就相同。
     *
     * <p><b>只是改状态不够</b>：{@code status} 变了，拦截器下一个请求就会拒掉旧 token
     * （{@code requireActive} 每次都比对）。所以这里不需要额外递增 token_version。
     */
    boolean updateStatus(long userId, String status, long now);

    /** 该账号有效角色代码，顺序固定（ADMIN → MEMBER → NORMAL），前端不用再排。 */
    List<String> findRoleCodes(long userId);

    /**
     * 全量替换角色：先软删旧行、再插新行，只留一个有效集合。
     *
     * <p>增量（"加一个 / 删一个"）会让"这个账号到底有哪些角色"变成两次请求之间的中间态问题，
     * 而角色直接决定权限，中间态就是越权窗口。全量替换让一次请求只有一个结果。
     */
    void replaceRoles(long userId, List<Long> roleIds, long operatorId, long now);

    /** {@code role_code → id}。未知代码返回空，由用例层报 1040。 */
    Optional<Long> findRoleId(String roleCode);

    /** 全部系统角色（只读展示用）。 */
    List<String> allRoleCodes();

    List<AdminUserFamily> findFamilies(long userId);

    /** active 且持有 ROLE_ADMIN 的人数。删/禁用/降级前的"最后一个管理员"校验靠它。 */
    long countActiveAdmins();

    boolean hasRole(long userId, String roleCode);
}
