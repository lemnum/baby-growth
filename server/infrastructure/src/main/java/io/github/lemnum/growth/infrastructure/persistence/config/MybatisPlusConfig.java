package io.github.lemnum.growth.infrastructure.persistence.config;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.BlockAttackInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.OptimisticLockerInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import io.github.lemnum.growth.infrastructure.persistence.mapper.AdminAuditMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.AdminConfigMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.AdminUserMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.AccessMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.AlbumMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.GrowthRecordMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.ChildMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.ChildVaccinationMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.VaccineCatalogMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.DiaryCommentMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.DiaryChildMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.DiaryLikeMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.DiaryMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.FamilyMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.FamilyInviteMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.FamilyDeletionMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.FamilyMemberMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.FamilyRoleMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.IdempotencyKeyMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.FileAssetMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.LoginSessionMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.ModerationMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.NotificationMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.RegistrationInviteMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.RegistrationInviteUseMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.SmsCodeMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.SmsSendLogMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.SysRoleMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.SysUserIdentityMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.SysUserMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.SysUserRoleMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.SystemConfigMapper;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.mapper.MapperFactoryBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.ImportRuntimeHints;

/**
 * MyBatis-Plus 装配。
 *
 * <p><b>为什么不用 {@code @MapperScan}</b>：AOT 会把扫描结果固化成 {@code MapperFactoryBean}
 * 的 BeanDefinition，但那条路径只写 {@code mapperInterface} 与 {@code addToConfig}，不带
 * {@code sqlSessionTemplate}；native 镜像一启动就报
 * <pre>Property 'sqlSessionFactory' or 'sqlSessionTemplate' are required</pre>
 * 所以每个 Mapper 在这里显式声明成 {@code @Bean}。<b>新增 Mapper 时必须在这里补一行。</b>
 *
 * <p>分页方言是 {@link DbType#SQLITE}。时间轴用游标分页，但管理端列表（用户、回收站）
 * 仍会用到 LIMIT/OFFSET。
 */
@Configuration(proxyBeanMethods = false)
@ImportRuntimeHints(PersistenceRuntimeHints.class)
public class MybatisPlusConfig {

    @Bean
    public MybatisPlusInterceptor mybatisPlusInterceptor() {
        PaginationInnerInterceptor pagination = new PaginationInnerInterceptor(DbType.SQLITE);
        // 单页最多 100 条：家庭日记的流式接口不需要更大，也顺手防了刷接口
        pagination.setMaxLimit(100L);

        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
        interceptor.addInnerInterceptor(pagination);
        interceptor.addInnerInterceptor(new OptimisticLockerInnerInterceptor());
        // UPDATE/DELETE 不带 WHERE 直接抛异常：SQLite 没有权限体系，一次手滑就是全表
        interceptor.addInnerInterceptor(new BlockAttackInnerInterceptor());
        return interceptor;
    }

    @Bean
    public MapperFactoryBean<SysUserMapper> sysUserMapper(SqlSessionTemplate template) {
        return mapper(SysUserMapper.class, template);
    }

    /** 统一鉴权：角色码 / 权限码 / 超管标识三条只读查询。 */
    @Bean
    public MapperFactoryBean<AccessMapper> accessMapper(SqlSessionTemplate template) {
        return mapper(AccessMapper.class, template);
    }

    @Bean
    public MapperFactoryBean<SysUserIdentityMapper> sysUserIdentityMapper(SqlSessionTemplate template) {
        return mapper(SysUserIdentityMapper.class, template);
    }

    @Bean
    public MapperFactoryBean<SysRoleMapper> sysRoleMapper(SqlSessionTemplate template) {
        return mapper(SysRoleMapper.class, template);
    }

    @Bean
    public MapperFactoryBean<SysUserRoleMapper> sysUserRoleMapper(SqlSessionTemplate template) {
        return mapper(SysUserRoleMapper.class, template);
    }

    @Bean
    public MapperFactoryBean<SystemConfigMapper> systemConfigMapper(SqlSessionTemplate template) {
        return mapper(SystemConfigMapper.class, template);
    }

    @Bean
    public MapperFactoryBean<LoginSessionMapper> loginSessionMapper(SqlSessionTemplate template) {
        return mapper(LoginSessionMapper.class, template);
    }

    @Bean
    public MapperFactoryBean<SmsCodeMapper> smsCodeMapper(SqlSessionTemplate template) {
        return mapper(SmsCodeMapper.class, template);
    }

    @Bean
    public MapperFactoryBean<SmsSendLogMapper> smsSendLogMapper(SqlSessionTemplate template) {
        return mapper(SmsSendLogMapper.class, template);
    }

    /** 通知域：四张表共用一个 Mapper（含 CAS / upsert / 聚合查询）。 */
    @Bean
    public MapperFactoryBean<NotificationMapper> notificationMapper(SqlSessionTemplate template) {
        return mapper(NotificationMapper.class, template);
    }

    @Bean
    public MapperFactoryBean<FamilyMapper> familyMapper(SqlSessionTemplate template) {
        return mapper(FamilyMapper.class, template);
    }

    @Bean
    public MapperFactoryBean<FamilyMemberMapper> familyMemberMapper(SqlSessionTemplate template) {
        return mapper(FamilyMemberMapper.class, template);
    }

    @Bean
    public MapperFactoryBean<FamilyRoleMapper> familyRoleMapper(SqlSessionTemplate template) {
        return mapper(FamilyRoleMapper.class, template);
    }

    @Bean
    public MapperFactoryBean<FamilyInviteMapper> familyInviteMapper(SqlSessionTemplate template) {
        return mapper(FamilyInviteMapper.class, template);
    }

    @Bean
    public MapperFactoryBean<FamilyDeletionMapper> familyDeletionMapper(SqlSessionTemplate template) {
        return mapper(FamilyDeletionMapper.class, template);
    }

    @Bean
    public MapperFactoryBean<ChildMapper> childMapper(SqlSessionTemplate template) {
        return mapper(ChildMapper.class, template);
    }

    @Bean
    public MapperFactoryBean<GrowthRecordMapper> growthRecordMapper(SqlSessionTemplate template) {
        return mapper(GrowthRecordMapper.class, template);
    }

    /** 疫苗接种：宝宝接种表（含状态机 CAS 的写方法）。 */
    @Bean
    public MapperFactoryBean<ChildVaccinationMapper> childVaccinationMapper(SqlSessionTemplate template) {
        return mapper(ChildVaccinationMapper.class, template);
    }

    /** 疫苗目录三层只读查询，没有实体（不写库），所以只登记 Mapper。 */
    @Bean
    public MapperFactoryBean<VaccineCatalogMapper> vaccineCatalogMapper(SqlSessionTemplate template) {
        return mapper(VaccineCatalogMapper.class, template);
    }

    @Bean
    public MapperFactoryBean<DiaryMapper> diaryMapper(SqlSessionTemplate template) {
        return mapper(DiaryMapper.class, template);
    }

    /** 日记与宝宝的多对多关联（V26 多宝宝日记）。 */
    @Bean
    public MapperFactoryBean<DiaryChildMapper> diaryChildMapper(SqlSessionTemplate template) {
        return mapper(DiaryChildMapper.class, template);
    }

    /** 相册只用两条只读 SQL，没有实体，所以只登记 Mapper。 */
    @Bean
    public MapperFactoryBean<AlbumMapper> albumMapper(SqlSessionTemplate template) {
        return mapper(AlbumMapper.class, template);
    }

    @Bean
    public MapperFactoryBean<DiaryLikeMapper> diaryLikeMapper(SqlSessionTemplate template) {
        return mapper(DiaryLikeMapper.class, template);
    }

    @Bean
    public MapperFactoryBean<DiaryCommentMapper> diaryCommentMapper(SqlSessionTemplate template) {
        return mapper(DiaryCommentMapper.class, template);
    }

    @Bean
    public MapperFactoryBean<IdempotencyKeyMapper> idempotencyKeyMapper(SqlSessionTemplate template) {
        return mapper(IdempotencyKeyMapper.class, template);
    }

    @Bean
    public MapperFactoryBean<FileAssetMapper> fileAssetMapper(SqlSessionTemplate template) {
        return mapper(FileAssetMapper.class, template);
    }

    @Bean
    public MapperFactoryBean<RegistrationInviteMapper> registrationInviteMapper(SqlSessionTemplate template) {
        return mapper(RegistrationInviteMapper.class, template);
    }

    @Bean
    public MapperFactoryBean<RegistrationInviteUseMapper> registrationInviteUseMapper(SqlSessionTemplate template) {
        return mapper(RegistrationInviteUseMapper.class, template);
    }

    // ---------------- 管理端 ----------------
    /** 人工审核工作台：跨家庭的待审查询与决策 CAS。 */
    @Bean
    public MapperFactoryBean<ModerationMapper> moderationMapper(SqlSessionTemplate template) {
        return mapper(ModerationMapper.class, template);
    }

    @Bean
    public MapperFactoryBean<AdminUserMapper> adminUserMapper(SqlSessionTemplate template) {
        return mapper(AdminUserMapper.class, template);
    }

    @Bean
    public MapperFactoryBean<AdminConfigMapper> adminConfigMapper(SqlSessionTemplate template) {
        return mapper(AdminConfigMapper.class, template);
    }

    @Bean
    public MapperFactoryBean<AdminAuditMapper> adminAuditMapper(SqlSessionTemplate template) {
        return mapper(AdminAuditMapper.class, template);
    }

    private static <T> MapperFactoryBean<T> mapper(Class<T> type, SqlSessionTemplate template) {
        MapperFactoryBean<T> bean = new MapperFactoryBean<>(type);
        bean.setSqlSessionTemplate(template);
        return bean;
    }
}
