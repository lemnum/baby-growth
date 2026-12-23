package io.github.lemnum.growth.infrastructure.persistence.config;

import io.github.lemnum.growth.application.model.Views;
import io.github.lemnum.growth.infrastructure.persistence.entity.AdminConfigData;
import io.github.lemnum.growth.infrastructure.persistence.entity.AdminUserDetailData;
import io.github.lemnum.growth.infrastructure.persistence.entity.Child;
import io.github.lemnum.growth.infrastructure.persistence.entity.ChildVaccination;
import io.github.lemnum.growth.infrastructure.persistence.entity.GrowthRecord;
import io.github.lemnum.growth.infrastructure.persistence.entity.Diary;
import io.github.lemnum.growth.infrastructure.persistence.entity.DiaryChild;
import io.github.lemnum.growth.infrastructure.persistence.entity.DiaryComment;
import io.github.lemnum.growth.infrastructure.persistence.entity.DiaryLike;
import io.github.lemnum.growth.infrastructure.persistence.entity.Family;
import io.github.lemnum.growth.infrastructure.persistence.entity.FamilyInvite;
import io.github.lemnum.growth.infrastructure.persistence.entity.FamilyMember;
import io.github.lemnum.growth.infrastructure.persistence.entity.FileAsset;
import io.github.lemnum.growth.infrastructure.persistence.entity.IdempotencyKey;
import io.github.lemnum.growth.infrastructure.persistence.entity.LoginSession;
import io.github.lemnum.growth.infrastructure.persistence.entity.ModerationRow;
import io.github.lemnum.growth.infrastructure.persistence.entity.NotificationChannelBinding;
import io.github.lemnum.growth.infrastructure.persistence.entity.NotificationDelivery;
import io.github.lemnum.growth.infrastructure.persistence.entity.NotificationPreference;
import io.github.lemnum.growth.infrastructure.persistence.entity.NotificationQuota;
import io.github.lemnum.growth.infrastructure.persistence.entity.RegistrationInvite;
import io.github.lemnum.growth.infrastructure.persistence.entity.RegistrationInviteUse;
import io.github.lemnum.growth.infrastructure.persistence.entity.SmsCode;
import io.github.lemnum.growth.infrastructure.persistence.entity.SmsSendLog;
import io.github.lemnum.growth.infrastructure.persistence.entity.SysUser;
import io.github.lemnum.growth.infrastructure.persistence.entity.SysUserIdentity;
import io.github.lemnum.growth.infrastructure.persistence.entity.SysUserRole;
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
import io.github.lemnum.growth.infrastructure.persistence.mapper.FileAssetMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.IdempotencyKeyMapper;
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
import org.springframework.aot.hint.MemberCategory;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;

/**
 * native 镜像的反射 / 代理登记。
 *
 * <p>MyBatis-Plus 3.5.17 起自带 {@code mybatis-plus-spring-boot-native-image}，TypeHandler 与
 * {@code mapper-locations} 下的 XML 会被自动登记；但 Mapper 是我们用 {@code @Bean} 手工注册的，
 * 代理类、实体字段访问、Mapper 接口方法都要自己补。
 *
 * <p><b>新增实体或 Mapper 时，在下面的数组里各补一行。</b>
 */
public class PersistenceRuntimeHints implements RuntimeHintsRegistrar {

    private static final Class<?>[] ENTITIES = {
            SysUser.class, SysUserIdentity.class, SysUserRole.class,
            LoginSession.class, SmsCode.class, SmsSendLog.class, IdempotencyKey.class,
            Family.class, FamilyMember.class, FamilyInvite.class,
            Child.class, GrowthRecord.class, Diary.class, DiaryChild.class, FileAsset.class, DiaryLike.class, DiaryComment.class,
            ChildVaccination.class,
            RegistrationInvite.class, RegistrationInviteUse.class,
            AdminUserDetailData.class, AdminConfigData.class, ModerationRow.class,
            NotificationPreference.class, NotificationQuota.class,
            NotificationChannelBinding.class, NotificationDelivery.class
    };

    private static final Class<?>[] MAPPERS = {
            SysUserMapper.class, SysUserIdentityMapper.class, SysRoleMapper.class, SysUserRoleMapper.class,
            SystemConfigMapper.class, LoginSessionMapper.class, SmsCodeMapper.class, SmsSendLogMapper.class,
            IdempotencyKeyMapper.class,
            FamilyMapper.class, FamilyMemberMapper.class, FamilyRoleMapper.class, FamilyInviteMapper.class,
            FamilyDeletionMapper.class,
            ChildMapper.class, GrowthRecordMapper.class, DiaryMapper.class, DiaryChildMapper.class, FileAssetMapper.class,
            DiaryLikeMapper.class, DiaryCommentMapper.class,
            ChildVaccinationMapper.class, VaccineCatalogMapper.class,
            RegistrationInviteMapper.class, RegistrationInviteUseMapper.class,
            AdminUserMapper.class, AdminConfigMapper.class, AdminAuditMapper.class,
            // 统一鉴权：三条只读查询，没有实体
            AccessMapper.class,
            ModerationMapper.class,
            NotificationMapper.class,
            // 相册没有实体类（两条只读聚合 SQL），只登记代理
            AlbumMapper.class
    };

    @Override
    public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
        for (Class<?> entity : ENTITIES) {
            hints.reflection().registerType(entity,
                    MemberCategory.INVOKE_DECLARED_CONSTRUCTORS,
                    MemberCategory.INVOKE_PUBLIC_METHODS,
                    MemberCategory.ACCESS_DECLARED_FIELDS);
        }
        for (Class<?> mapper : MAPPERS) {
            // Mapper 运行期是 JDK 动态代理，代理类必须构建期登记
            hints.proxies().registerJdkProxy(mapper);
            hints.reflection().registerType(mapper, MemberCategory.INVOKE_PUBLIC_METHODS);
        }

        // Views 里的 record 有两类用途，都要能反射访问：
        //   1. MyBatis 的 resultMap 用 constructor 映射（<constructor><arg .../>），
        //      运行期要 getDeclaredConstructor(...).newInstance(...)；
        //   2. Jackson 序列化成 JSON 时要调 accessor。
        // 不登记的症状是 NoSuchMethodException: Views$XxxView.<init>(...)，
        // 表面是"登录失败/服务开小差"，实际是反射元数据缺失。
        // 40 个 record 手写必然漏（第一次就漏了 PasswordCredential），所以遍历。
        for (Class<?> nested : Views.class.getDeclaredClasses()) {
            if (!nested.isRecord()) {
                continue;
            }
            hints.reflection().registerType(nested,
                    MemberCategory.INVOKE_DECLARED_CONSTRUCTORS,
                    MemberCategory.INVOKE_PUBLIC_METHODS,
                    MemberCategory.ACCESS_DECLARED_FIELDS);
        }
    }
}
