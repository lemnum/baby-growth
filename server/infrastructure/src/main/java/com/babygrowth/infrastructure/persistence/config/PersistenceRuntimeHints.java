package com.babygrowth.infrastructure.persistence.config;

import com.babygrowth.application.model.Views;
import com.babygrowth.infrastructure.persistence.entity.AdminConfigData;
import com.babygrowth.infrastructure.persistence.entity.AdminUserDetailData;
import com.babygrowth.infrastructure.persistence.entity.Child;
import com.babygrowth.infrastructure.persistence.entity.ChildVaccination;
import com.babygrowth.infrastructure.persistence.entity.GrowthRecord;
import com.babygrowth.infrastructure.persistence.entity.Diary;
import com.babygrowth.infrastructure.persistence.entity.DiaryComment;
import com.babygrowth.infrastructure.persistence.entity.DiaryLike;
import com.babygrowth.infrastructure.persistence.entity.Family;
import com.babygrowth.infrastructure.persistence.entity.FamilyInvite;
import com.babygrowth.infrastructure.persistence.entity.FamilyMember;
import com.babygrowth.infrastructure.persistence.entity.FileAsset;
import com.babygrowth.infrastructure.persistence.entity.IdempotencyKey;
import com.babygrowth.infrastructure.persistence.entity.LoginSession;
import com.babygrowth.infrastructure.persistence.entity.ModerationRow;
import com.babygrowth.infrastructure.persistence.entity.NotificationChannelBinding;
import com.babygrowth.infrastructure.persistence.entity.NotificationDelivery;
import com.babygrowth.infrastructure.persistence.entity.NotificationPreference;
import com.babygrowth.infrastructure.persistence.entity.NotificationQuota;
import com.babygrowth.infrastructure.persistence.entity.RegistrationInvite;
import com.babygrowth.infrastructure.persistence.entity.RegistrationInviteUse;
import com.babygrowth.infrastructure.persistence.entity.SmsCode;
import com.babygrowth.infrastructure.persistence.entity.SmsSendLog;
import com.babygrowth.infrastructure.persistence.entity.SysUser;
import com.babygrowth.infrastructure.persistence.entity.SysUserIdentity;
import com.babygrowth.infrastructure.persistence.entity.SysUserRole;
import com.babygrowth.infrastructure.persistence.mapper.AdminAuditMapper;
import com.babygrowth.infrastructure.persistence.mapper.AdminConfigMapper;
import com.babygrowth.infrastructure.persistence.mapper.AdminUserMapper;
import com.babygrowth.infrastructure.persistence.mapper.AccessMapper;
import com.babygrowth.infrastructure.persistence.mapper.AlbumMapper;
import com.babygrowth.infrastructure.persistence.mapper.GrowthRecordMapper;
import com.babygrowth.infrastructure.persistence.mapper.ChildMapper;
import com.babygrowth.infrastructure.persistence.mapper.ChildVaccinationMapper;
import com.babygrowth.infrastructure.persistence.mapper.VaccineCatalogMapper;
import com.babygrowth.infrastructure.persistence.mapper.DiaryCommentMapper;
import com.babygrowth.infrastructure.persistence.mapper.DiaryLikeMapper;
import com.babygrowth.infrastructure.persistence.mapper.DiaryMapper;
import com.babygrowth.infrastructure.persistence.mapper.FamilyMapper;
import com.babygrowth.infrastructure.persistence.mapper.FamilyInviteMapper;
import com.babygrowth.infrastructure.persistence.mapper.FamilyDeletionMapper;
import com.babygrowth.infrastructure.persistence.mapper.FamilyMemberMapper;
import com.babygrowth.infrastructure.persistence.mapper.FamilyRoleMapper;
import com.babygrowth.infrastructure.persistence.mapper.FileAssetMapper;
import com.babygrowth.infrastructure.persistence.mapper.IdempotencyKeyMapper;
import com.babygrowth.infrastructure.persistence.mapper.LoginSessionMapper;
import com.babygrowth.infrastructure.persistence.mapper.ModerationMapper;
import com.babygrowth.infrastructure.persistence.mapper.NotificationMapper;
import com.babygrowth.infrastructure.persistence.mapper.RegistrationInviteMapper;
import com.babygrowth.infrastructure.persistence.mapper.RegistrationInviteUseMapper;
import com.babygrowth.infrastructure.persistence.mapper.SmsCodeMapper;
import com.babygrowth.infrastructure.persistence.mapper.SmsSendLogMapper;
import com.babygrowth.infrastructure.persistence.mapper.SysRoleMapper;
import com.babygrowth.infrastructure.persistence.mapper.SysUserIdentityMapper;
import com.babygrowth.infrastructure.persistence.mapper.SysUserMapper;
import com.babygrowth.infrastructure.persistence.mapper.SysUserRoleMapper;
import com.babygrowth.infrastructure.persistence.mapper.SystemConfigMapper;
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
            Child.class, GrowthRecord.class, Diary.class, FileAsset.class, DiaryLike.class, DiaryComment.class,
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
            ChildMapper.class, GrowthRecordMapper.class, DiaryMapper.class, FileAssetMapper.class,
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
