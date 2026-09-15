package com.rescue.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rescue.entity.ReportCategory;
import com.rescue.entity.ReportScene;
import com.rescue.mapper.ReportCategoryMapper;
import com.rescue.mapper.ReportSceneMapper;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;

/**
 * 报备类型（两级）与场景的配置：增删改查、按救援来源 / 服务类型匹配场景，以及从《报备.xlsx》来的默认数据。
 * 库里一条分类都没有时开机自动灌入默认数据，之后全凭页面配置。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReportSceneService {

    public static final String SOURCE_ALL = "all";
    public static final String SOURCE_INCLUDE = "include";
    public static final String SOURCE_EXCLUDE = "exclude";

    public static final String INPUT_NONE = "none";
    public static final String INPUT_CUSTOMER = "customer";
    public static final String INPUT_BOOK_TIME = "book_time";
    public static final String INPUT_SUBSIDY = "subsidy";
    public static final String INPUT_CRANE_QUOTE = "crane_quote";
    public static final String INPUT_TRAP_BARGAIN = "trap_bargain";

    public static final String DEFAULT_REPLY = "已记录";
    public static final String DEFAULT_CUSTOMER_TEMPLATE =
            "工单号：{workId}\n车牌号：{vehNo}\n服务项目：{category}\n报备内容：{remark}";

    private final ReportCategoryMapper categoryMapper;
    private final ReportSceneMapper sceneMapper;
    private final ObjectMapper objectMapper;

    @PostConstruct
    public void seedIfEmpty() {
        try {
            if (categoryMapper.selectCount(null) == 0) {
                log.info("[report] 报备类型表为空，灌入默认配置");
                seedDefaults();
            }
        } catch (Exception e) {
            // 表还没建（老库没跑 report.sql）时别把整个应用拖死，页面会提示
            log.warn("[report] 默认配置初始化失败: {}", e.getMessage());
        }
    }

    // ── 查询 ────────────────────────────────────────────────────

    public List<ReportCategory> listCategories() {
        return categoryMapper.selectList(new LambdaQueryWrapper<ReportCategory>()
                .orderByAsc(ReportCategory::getSortNo).orderByAsc(ReportCategory::getId));
    }

    public List<ReportScene> listScenes() {
        return sceneMapper.selectList(new LambdaQueryWrapper<ReportScene>()
                .orderByAsc(ReportScene::getSortNo).orderByAsc(ReportScene::getId));
    }

    public ReportScene getScene(Long id) {
        return id == null ? null : sceneMapper.selectById(id);
    }

    public ReportCategory getCategory(Long id) {
        return id == null ? null : categoryMapper.selectById(id);
    }

    /** 「一级 / 二级 / 场景」 */
    public String scenePath(ReportScene scene) {
        if (scene == null) return "";
        ReportCategory second = getCategory(scene.getCategoryId());
        ReportCategory first = second == null ? null : getCategory(second.getParentId());
        StringBuilder sb = new StringBuilder();
        if (first != null) sb.append(first.getName()).append(" / ");
        if (second != null) sb.append(second.getName()).append(" / ");
        return sb.append(scene.getName()).toString();
    }

    /**
     * 在某个分类（一级或二级，null = 全部）下，按救援来源和服务类型挑一个适用的场景。
     * 多个都适用时按 sortNo 取第一个，random=true 时随机挑一个。
     */
    public ReportScene match(Long categoryId, Integer orgId, Integer rescueType, boolean random) {
        List<ReportScene> candidates = new ArrayList<>();
        Set<Long> categoryIds = categoryScope(categoryId);
        for (ReportScene s : listScenes()) {
            if (Boolean.FALSE.equals(s.getEnabled())) continue;
            if (categoryIds != null && !categoryIds.contains(s.getCategoryId())) continue;
            if (!sourceApplies(s, orgId)) continue;
            if (!serviceTypeApplies(s, rescueType)) continue;
            candidates.add(s);
        }
        if (candidates.isEmpty()) return null;
        return random ? candidates.get(new Random().nextInt(candidates.size())) : candidates.get(0);
    }

    /** categoryId 是一级时展开成它下面所有二级；null 表示不限 */
    private Set<Long> categoryScope(Long categoryId) {
        if (categoryId == null) return null;
        Set<Long> ids = new HashSet<>();
        ids.add(categoryId);
        for (ReportCategory c : listCategories()) {
            if (categoryId.equals(c.getParentId())) ids.add(c.getId());
        }
        return ids;
    }

    public boolean sourceApplies(ReportScene s, Integer orgId) {
        String mode = s.getSourceMode() == null ? SOURCE_ALL : s.getSourceMode();
        if (SOURCE_ALL.equals(mode)) return true;
        List<Integer> ids = readIntList(s.getSourceOrgIdsJson());
        boolean listed = orgId != null && ids.contains(orgId);
        return SOURCE_INCLUDE.equals(mode) ? listed : !listed;
    }

    public boolean serviceTypeApplies(ReportScene s, Integer rescueType) {
        List<Integer> types = readIntList(s.getServiceTypesJson());
        return types.isEmpty() || (rescueType != null && types.contains(rescueType));
    }

    public List<Integer> readIntList(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return objectMapper.readValue(json, new TypeReference<List<Integer>>() {});
        } catch (Exception e) {
            return List.of();
        }
    }

    // ── 写 ──────────────────────────────────────────────────────

    public ReportCategory saveCategory(ReportCategory c) {
        if (c.getName() == null || c.getName().isBlank()) throw new IllegalArgumentException("类型名称不能为空");
        if (c.getParentId() != null) {
            ReportCategory parent = categoryMapper.selectById(c.getParentId());
            if (parent == null) throw new IllegalArgumentException("上级类型不存在");
            if (parent.getParentId() != null) throw new IllegalArgumentException("只支持两级类型");
        }
        c.setUpdatedAt(LocalDateTime.now());
        if (c.getId() == null) {
            if (c.getSortNo() == null) c.setSortNo(nextCategorySort(c.getParentId()));
            c.setCreatedAt(LocalDateTime.now());
            categoryMapper.insert(c);
        } else {
            ReportCategory old = categoryMapper.selectById(c.getId());
            if (old == null) throw new IllegalArgumentException("类型不存在");
            old.setName(c.getName());
            if (c.getSortNo() != null) old.setSortNo(c.getSortNo());
            old.setUpdatedAt(c.getUpdatedAt());
            categoryMapper.updateById(old);
            return old;
        }
        return c;
    }

    private int nextCategorySort(Long parentId) {
        int max = 0;
        for (ReportCategory c : listCategories()) {
            if (Objects.equals(c.getParentId(), parentId) && c.getSortNo() != null) max = Math.max(max, c.getSortNo());
        }
        return max + 1;
    }

    /** 删一级会连着删下面的二级和场景 */
    @Transactional
    public void deleteCategory(Long id) {
        List<Long> ids = new ArrayList<>();
        ids.add(id);
        for (ReportCategory c : listCategories()) {
            if (id.equals(c.getParentId())) ids.add(c.getId());
        }
        sceneMapper.delete(new LambdaQueryWrapper<ReportScene>().in(ReportScene::getCategoryId, ids));
        categoryMapper.deleteBatchIds(ids);
    }

    public ReportScene saveScene(ReportScene s) {
        if (s.getName() == null || s.getName().isBlank()) throw new IllegalArgumentException("场景名称不能为空");
        ReportCategory cat = getCategory(s.getCategoryId());
        if (cat == null || cat.getParentId() == null) throw new IllegalArgumentException("场景必须挂在二级类型下");
        if (s.getSourceMode() == null) s.setSourceMode(SOURCE_ALL);
        if (s.getInputType() == null) s.setInputType(INPUT_NONE);
        if (s.getSystemReply() == null || s.getSystemReply().isBlank()) s.setSystemReply(DEFAULT_REPLY);
        if (s.getNotifyCustomer() == null) s.setNotifyCustomer(false);
        if (s.getCsIntervene() == null) s.setCsIntervene(false);
        if (s.getEnabled() == null) s.setEnabled(true);
        if (Boolean.TRUE.equals(s.getNotifyCustomer())
                && (s.getCustomerTemplate() == null || s.getCustomerTemplate().isBlank())) {
            s.setCustomerTemplate(DEFAULT_CUSTOMER_TEMPLATE);
        }
        s.setUpdatedAt(LocalDateTime.now());
        if (s.getId() == null) {
            if (s.getSortNo() == null) s.setSortNo(nextSceneSort(s.getCategoryId()));
            s.setCreatedAt(LocalDateTime.now());
            sceneMapper.insert(s);
        } else {
            if (sceneMapper.selectById(s.getId()) == null) throw new IllegalArgumentException("场景不存在");
            sceneMapper.updateById(s);
        }
        return s;
    }

    private int nextSceneSort(Long categoryId) {
        int max = 0;
        for (ReportScene s : listScenes()) {
            if (categoryId.equals(s.getCategoryId()) && s.getSortNo() != null) max = Math.max(max, s.getSortNo());
        }
        return max + 1;
    }

    public void deleteScene(Long id) {
        sceneMapper.deleteById(id);
    }

    // ── 默认数据（《报备.xlsx》） ────────────────────────────────

    /** 清空后重灌默认配置 */
    @Transactional
    public void resetToDefaults() {
        sceneMapper.delete(null);
        categoryMapper.delete(null);
        seedDefaults();
    }

    private void seedDefaults() {
        int firstSort = 0;
        for (SeedFirst first : SEED) {
            ReportCategory c1 = insertCategory(null, first.name, ++firstSort);
            int secondSort = 0;
            for (SeedSecond second : first.children) {
                ReportCategory c2 = insertCategory(c1.getId(), second.name, ++secondSort);
                int sceneSort = 0;
                for (SeedScene sc : second.scenes) {
                    ReportScene s = new ReportScene();
                    s.setCategoryId(c2.getId());
                    s.setName(sc.name);
                    s.setSourceMode(SOURCE_ALL);
                    s.setSourceOrgIdsJson("[]");
                    s.setServiceTypesJson("[]");
                    s.setInputType(sc.inputType);
                    s.setSystemReply(sc.reply == null ? DEFAULT_REPLY : sc.reply);
                    s.setNotifyCustomer(sc.notifyCustomer);
                    s.setCustomerTemplate(sc.notifyCustomer ? DEFAULT_CUSTOMER_TEMPLATE : null);
                    s.setCsIntervene(sc.csIntervene);
                    s.setNote(sc.note);
                    s.setSortNo(++sceneSort);
                    s.setEnabled(true);
                    s.setCreatedAt(LocalDateTime.now());
                    s.setUpdatedAt(LocalDateTime.now());
                    sceneMapper.insert(s);
                }
            }
        }
    }

    private ReportCategory insertCategory(Long parentId, String name, int sort) {
        ReportCategory c = new ReportCategory();
        c.setParentId(parentId);
        c.setName(name);
        c.setSortNo(sort);
        c.setCreatedAt(LocalDateTime.now());
        c.setUpdatedAt(LocalDateTime.now());
        categoryMapper.insert(c);
        return c;
    }

    private record SeedScene(String name, String inputType, String reply, boolean notifyCustomer, boolean csIntervene, String note) {}
    private record SeedSecond(String name, List<SeedScene> scenes) {}
    private record SeedFirst(String name, List<SeedSecond> children) {}

    private static SeedScene sc(String name, String reply, boolean cs, String note) {
        return new SeedScene(name, INPUT_NONE, reply, false, cs, note);
    }
    private static SeedScene scCustomer(String name, String reply, String note) {
        return new SeedScene(name, INPUT_CUSTOMER, reply, true, true, note);
    }
    private static SeedScene scInput(String name, String inputType, String reply, boolean cs, String note) {
        return new SeedScene(name, inputType, reply, false, cs, note);
    }

    /**
     * 《报备.xlsx》的整理：一级 → 二级 → 情形。表里「机构控制」列区分的人保/非人保等，
     * 因为客户 ID 要从平台客户名录里选，这里先都按「全部来源」灌入并把机构说明放进备注，由页面再细化。
     * 「客服相关操作」写着向甲方报备的，按「报备客户」处理。
     */
    private static final List<SeedFirst> SEED = List.of(
        new SeedFirst("派单类", List.of(
            new SeedSecond("反馈所需时效较长", List.of(
                sc("客户同意（人保）", "已记录", true, "机构控制：人保"),
                sc("客户同意（非人保）", "已记录，请先正常安排", true, "机构控制：非人保"),
                sc("客户等不及", "收到，请调度退回订单", true, null))),
            new SeedSecond("拒单/要求改派", List.of(
                sc("无师傅", "收到，请调度退回订单", true, null),
                sc("地址、目的地问题要求改派其他服务商", "收到，请调度退回订单", true, null))),
            new SeedSecond("取消订单", List.of(
                sc("车主取消（车辆故障恢复、由其他方安排等）", "收到，平台客服将在核实后取消", true, null),
                sc("事故车，已说服客户取消故障订单", "收到，平台客服将在核实后取消", true, null),
                sc("订单重复", "收到，平台客服将在核实后取消", true, null),
                sc("非正常路段客户同意取消订单（高速、高架）", "收到，平台客服将在核实后取消", true, null),
                sc("车主等不及同意取消", "收到，平台客服将在核实后取消", true, null),
                sc("车主希望改时间，先取消", "收到，平台客服将在核实后取消", true, null),
                sc("车牌号报错，客户同意取消", "收到，平台客服将在核实后取消", true, null),
                sc("无法施救要求取消", "收到，平台客服将在核实后取消", true, null))),
            new SeedSecond("事故车报备/询问是否安排", List.of(
                scCustomer("事故车报备/询问是否安排", "收到，请等待平台客服确认和通知", "客服相关操作：向甲方报备"))),
            new SeedSecond("改项目", List.of(
                scCustomer("修改项目/增加项目（需报备机构）", "收到，请等待平台客服确认和通知",
                        "机构控制：人保、太平洋、紫金、永诚、安华、大地均需报备；客服操作：反馈甲方，截图留存"),
                sc("修改项目/增加项目（无需报备机构）", "已记录，请直接自行修改", false, "机构控制：平安、国寿、中华无需报备，直接修改"),
                scCustomer("架小轮（需报备机构）", "已记录，请自行添加项目",
                        "机构控制：厦门平安、青岛平安、山东平安；建议采用机器人直接向甲方报备"),
                sc("架小轮（其他）", "收到，请自行添加项目", false, "机构控制：其他"))),
            new SeedSecond("转预约", List.of(
                scInput("反馈客户需要延迟安排", INPUT_BOOK_TIME, "收到，请自行将订单转为预约单", true, null),
                scInput("报备预约（需客服转预约）", INPUT_BOOK_TIME, "收到，平台客服将在核实后转为预约", true, "机构控制：人保、辽宁太平洋"),
                scInput("报备预约（其他）", INPUT_BOOK_TIME, "收到，请自行转预约", false, "机构控制：其他"))))),
        new SeedFirst("拍照问题报备", List.of(
            new SeedSecond("无故障码", List.of(scCustomer("无故障码", "已记录", "平安订单需报备，其他机构要求需要详细整理；建议机器人直接向甲方报备"))),
            new SeedSecond("无车牌", List.of(scCustomer("无车牌", "已记录", "建议采用机器人直接向甲方报备"))),
            new SeedSecond("无好评照报备", List.of(scCustomer("无好评照报备", "已记录", "建议采用机器人直接向甲方报备"))),
            new SeedSecond("无行驶证", List.of(scCustomer("无行驶证", "已记录", "建议采用机器人直接向甲方报备"))),
            new SeedSecond("仪表盘不亮", List.of(scCustomer("仪表盘不亮", "已记录", "建议采用机器人直接向甲方报备"))),
            new SeedSecond("因特殊原因拍不了某种照片", List.of(scCustomer("因特殊原因拍不了某种照片", "已记录", "建议采用机器人直接向甲方报备"))),
            new SeedSecond("电瓶检测仪异常值报备", List.of(scCustomer("电瓶检测仪异常值报备", "已记录", "建议采用机器人直接向甲方报备"))),
            new SeedSecond("反馈无门头照", List.of(scCustomer("反馈无门头照", "已记录", "建议采用机器人直接向甲方报备"))),
            new SeedSecond("反馈其他照片异常", List.of(scCustomer("反馈其他照片异常", "已记录", "建议采用机器人直接向甲方报备"))))),
        new SeedFirst("地址问题", List.of(
            new SeedSecond("反馈救援地点预订单不符需变更", List.of(
                sc("仍由己方承接", "已记录，请输入正确地址", false, null),
                sc("要求改派", "收到，请调度退回订单", true, null))),
            new SeedSecond("反馈目的地变更", List.of(
                scCustomer("有目的地的事故订单（需报备）", "已记录，请关注平台客服通知", "机构控制：江苏人保有目的地的订单事故订单（阳光）、小鹏；建议机器人直接向甲方报备"),
                sc("其他故障订单", "已记录，请输入正确地址", false, "机构控制：其他故障订单"))),
            new SeedSecond("报备目的地非维修单位", List.of(
                scCustomer("报备目的地非维修单位", "已记录，请关注平台客服通知", "客服相关操作：向甲方报备"))))),
        new SeedFirst("费用问题", List.of(
            new SeedSecond("申请补贴", List.of(
                scInput("申请补贴", INPUT_SUBSIDY, "录入金额及事由", true, "按项目设置警戒线，线内直接记录，超限客服介入，并通知供应商经理"))),
            new SeedSecond("吊车报价", List.of(
                scInput("吊车报价", INPUT_CRANE_QUOTE, "已记录，请等待平台客服确认", true, "涉及统一议价界面，一并计算"))),
            new SeedSecond("困境议价", List.of(
                scInput("困境议价", INPUT_TRAP_BARGAIN, "已记录，请等待平台客服确认", true, "涉及统一议价界面，一并计算"))),
            new SeedSecond("复杂事故订单议价", List.of(
                scInput("复杂事故订单议价", INPUT_TRAP_BARGAIN, "已记录，请等待平台客服确认", true, null))))),
        new SeedFirst("报备线下", List.of(
            new SeedSecond("报备为线下H5", List.of(sc("报备为线下H5", "已记录，请调度自行发送H5链接", false, null))),
            new SeedSecond("报备为纯线下非H5", List.of(sc("报备为纯线下非H5", "已记录", true, null))),
            new SeedSecond("线下要求介入完成", List.of(sc("线下要求介入完成", "收到，请调度自行介入完成", false,
                    "后续处理：给供应商调度端开放权限，对线下订单给与状态介入、照片上传功能"))))),
        new SeedFirst("其他", List.of(
            new SeedSecond("联系不上车主", List.of(scCustomer("联系不上车主", "收到，平台客服将尝试联系处理", "客服相关操作：反馈甲方看有没有其他联系方式"))),
            new SeedSecond("反馈客户提出特殊要求", List.of(sc("反馈客户提出特殊要求", "收到，平台客服将尝试联系处理，请等待客服通知", true, null))),
            new SeedSecond("无好评报备", List.of(sc("无好评报备", "已记录", false, null))),
            new SeedSecond("开车上板/免责报备", List.of(sc("开车上板/免责报备", "收到，平台不建议开车上板，请做好安全措施，并留存证据", false, null)))))
    );
}
