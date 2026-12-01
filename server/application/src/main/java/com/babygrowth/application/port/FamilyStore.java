package com.babygrowth.application.port;

import com.babygrowth.application.model.Views.ChildBrief;
import com.babygrowth.application.model.Views.ChildView;
import com.babygrowth.application.model.Views.MemberView;
import com.babygrowth.application.model.Views.MyFamilyView;
import com.babygrowth.application.model.Views.SwitchView;
import java.util.List;
import java.util.Optional;

/**
 * 家庭域出站端口：家庭、成员、家庭开关、宝宝档案。
 *
 * <p>家庭开关只做读写，不做"默认值回填"——建家庭时就把 5 行插满，
 * 读路径上不再有 fallback 分支（07 §2.2 第 3 步）。
 */
public interface FamilyStore {

    long createFamily(String name, int maxMembers, long now);

    /** 建家庭时 owner_member_id 要等成员行插入后才知道，同一事务内回填。 */
    void setOwnerMember(long familyId, long memberId);

    long addMember(long familyId, long userId, String role, long now);

    /** 一次查全成员 + 家庭状态，避免两次往返。 */
    Optional<MemberView> findActiveMember(long familyId, long userId);

    /**
     * 「我的家庭」：我所在的 active/frozen 家庭 + 我的角色 + 实时成员数。
     *
     * <p>不含 purging（已在清理）与已删除的家庭。
     */
    List<MyFamilyView> listMyFamilies(long userId);

    /** 一次取回多个家庭的宝宝；{@code familyIds} 为空时调用方应短路，不要传进来。 */
    List<ChildBrief> listChildrenOfFamilies(List<Long> familyIds);

    /**
     * 用户**自己创建**的有效家庭数（配额校验）。
     *
     * <p>不包含作为家长/小孩被邀请加入的家庭：配额约束的是"能建几个家"，不是"能在几个家里"。
     */
    int countOwnedFamiliesOfUser(long userId);

    Optional<SwitchView> findSwitch(long familyId, String permCode);

    void addSwitch(long familyId, String permCode, boolean allowParent, boolean allowKid, long now);

    long addChild(long familyId, String name, String gender, String birthday,
                  int birthOrder, long createdBy, long now);

    Optional<ChildView> findChild(long childId);

    int countChildren(long familyId);
}
