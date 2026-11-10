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
        ReportScene picked = random ? candidates.get(new Random().nextInt(candidates.size())) : candidates.get(0);
        ReportScene branch = resolveBranch(picked, orgId, rescueType);
        return branch != null ? branch : picked;
    }

    /**
     * 本地一行 report_scene = 平台的「场景 + 一条客户分支」：同一分类下**同名的行就是同一场景的各条分支**
     * （如「架小轮」= 适用客户 4 家平安 + 全部客户）。按订单来源 / 服务类型挑出这单实际走的那条，
     * 优先级同平台下发顺序：适用客户 > 排除客户 > 全部客户，同级按 sortNo。
     * 报备客户 / 客服介入 / 系统回复都挂在分支上，所以指定了场景也要再挑一次，不然 1069 的单会套上
     * 「适用客户」那条的规则。orgId 为空返回原行；没有一条适用返回 null（本地缺这个客户的分支）。
     */
    public ReportScene resolveBranch(ReportScene picked, Integer orgId, Integer rescueType) {
        if (picked == null || orgId == null) return picked;
        ReportScene best = null;
        for (ReportScene s : listScenes()) {
            if (!picked.getCategoryId().equals(s.getCategoryId()) || !picked.getName().equals(s.getName())) continue;
            if (Boolean.FALSE.equals(s.getEnabled())) continue;
            if (!sourceApplies(s, orgId) || !serviceTypeApplies(s, rescueType)) continue;
            if (best == null || branchRank(s) < branchRank(best)
                    || branchRank(s) == branchRank(best) && sortNo(s) < sortNo(best)) best = s;
        }
        return best;
    }

    /** 分支名：适用客户 / 排除客户 / 全部客户，与平台客户分支名一致 */
    public static String branchName(ReportScene s) {
        String mode = s.getSourceMode() == null ? SOURCE_ALL : s.getSourceMode();
        return SOURCE_INCLUDE.equals(mode) ? "适用客户" : SOURCE_EXCLUDE.equals(mode) ? "排除客户" : "全部客户";
    }

    private static int branchRank(ReportScene s) {
        String mode = s.getSourceMode() == null ? SOURCE_ALL : s.getSourceMode();
        return SOURCE_INCLUDE.equals(mode) ? 0 : SOURCE_EXCLUDE.equals(mode) ? 1 : 2;
    }

    private static int sortNo(ReportScene s) {
        return s.getSortNo() == null ? 0 : s.getSortNo();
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
                    s.setSourceMode(sc.sourceMode == null ? SOURCE_ALL : sc.sourceMode);
                    s.setSourceOrgIdsJson(writeIds(sc.sourceIds));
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

    private String writeIds(List<Integer> ids) {
        try {
            return objectMapper.writeValueAsString(ids == null ? List.of() : ids);
        } catch (Exception e) {
            return "[]";
        }
    }

    private record SeedScene(String name, String inputType, String reply, boolean notifyCustomer, boolean csIntervene,
                             String sourceMode, List<Integer> sourceIds, String note) {}
    private record SeedSecond(String name, List<SeedScene> scenes) {}
    private record SeedFirst(String name, List<SeedSecond> children) {}

    /**
     * 《分类汇总（梳理）-新版11.2.xlsx》的整理：一级（分类）→ 二级（情形，仅用于分组）→ 场景。
     * 「机构控制」列已按平台客户名录展开成具体公司编号（补单/第三方账号不含）：人保 = 名称含「中国人民」的 20 家
     * + 爱保科技(5478) + 车友部落(1129) + HZBZ(5489)；其余太平洋/平安/紫金/永诚/安华/大地/小鹏等按名称匹配。
     * 同一情形的「其他」行按「全部客户」(all) 处理（Excel 里「其他」= 全部客户）；导入平台时同一分类下同名场景只建一个场景，
     * 但该场景下每条本地场景各推一条客户分支，所以这类情形在平台上是「适用客户(限定)」+「全部客户(其他)」两条分支。
     * 「报备甲方/向甲方报备」→ 报备客户。
     */
    // —— 适用客户组（公司编号，来自平台客户名录；补单/第三方账号一律不含） ——
    private static final List<Integer> G_RENBAO = List.of(1016, 1169, 1208, 1399, 1419, 1513, 3129, 3134, 3151, 3155, 3156, 3214, 3277, 3382, 3429, 3431, 3675, 3724, 3770, 5483, 5478, 1129, 5489); // 23 家
    private static final List<Integer> G_XIUGAI = List.of(1016, 1169, 1208, 1399, 1419, 1513, 3129, 3134, 3151, 3155, 3156, 3214, 3277, 3382, 3429, 3431, 3675, 3724, 3770, 5483, 5478, 1129, 5489, 135, 4767, 4829, 4839, 5164, 5186, 1762, 2200, 5035, 5337, 1144, 3360, 4920, 5430, 4025, 4863, 5488, 5501, 5502, 5503, 4098); // 44 家
    private static final List<Integer> G_JIAXIAOLUN = List.of(4879, 4746, 4775, 4744); // 4 家
    private static final List<Integer> G_MUDIDI_BIANGENG = List.of(135, 1016, 1129, 1169, 1208, 1399, 1419, 1513, 3129, 3134, 3151, 3155, 3156, 3214, 3277, 3382, 3429, 3431, 3675, 3724, 3770, 4098, 4767, 4829, 4839, 5164, 5186, 5478, 5483, 5489); // 30 家
    private static final List<Integer> G_MUDIDI_FEI = List.of(1016, 1169, 1208, 1399, 1419, 1513, 3129, 3134, 3151, 3155, 3156, 3214, 3277, 3382, 3429, 3431, 3675, 3724, 3770, 5483, 5478, 1129, 5489, 4879, 135, 4767, 4829, 4839, 5164, 5186); // 30 家
    private static final List<Integer> G_BAOYUE = List.of(135, 1016, 1129, 1169, 1208, 1399, 1419, 1513, 3129, 3134, 3151, 3155, 3156, 3214, 3277, 3382, 3429, 3431, 3675, 3724, 3770, 4767, 4829, 4839, 5164, 5186, 5478, 5483, 5489); // 29 家
    private static final List<Integer> G_PINGAN = List.of(134, 3670, 4555, 4609, 4741, 4743, 4744, 4745, 4746, 4747, 4748, 4749, 4750, 4751, 4752, 4753, 4769, 4773, 4775, 4780, 4782, 4783, 4786, 4787, 4789, 4791, 4805, 4806, 4807, 4808, 4809, 4856, 4873, 4878, 4879, 5458, 5584, 5585); // 38 家

    private static final List<Integer> G_NONE = List.of();

    private static final List<SeedFirst> SEED = List.of(
        new SeedFirst("常规报备", List.of(
            new SeedSecond("修改项目/增加项目", List.of(
                new SeedScene("修改项目/增加项目", INPUT_NONE, "收到，请等待平台客服确认和通知", true, true, SOURCE_INCLUDE, G_XIUGAI, "机构控制：人保、太平洋、紫金、永诚、安华、大地、小鹏"),
                new SeedScene("修改项目/增加项目", INPUT_NONE, "已记录，请直接自行修改", false, false, SOURCE_ALL, G_NONE, "机构控制：其他（=全部客户），自行修改无需报备"))),
            new SeedSecond("架小轮", List.of(
                new SeedScene("架小轮", INPUT_NONE, "已记录，请自行添加项目", true, true, SOURCE_INCLUDE, G_JIAXIAOLUN, "机构控制：厦门平安、青岛平安、山东平安、福建平安"),
                new SeedScene("架小轮", INPUT_NONE, "收到，请自行添加项目", false, false, SOURCE_ALL, G_NONE, "机构控制：其他（=全部客户）"))),
            new SeedSecond("反馈救援地点预订单不符需变更-无需改派", List.of(
                new SeedScene("反馈救援地点预订单不符需变更-无需改派", INPUT_NONE, "已记录，请输入正确地址", false, false, SOURCE_ALL, G_NONE, "所有"))),
            new SeedSecond("反馈救援地点预订单不符需变更-要求改派", List.of(
                new SeedScene("反馈救援地点预订单不符需变更-要求改派", INPUT_NONE, "收到，请调度退回订单", false, true, SOURCE_ALL, G_NONE, "所有；要求改派其他服务商，调度退回订单"))),
            new SeedSecond("反馈目的地变更", List.of(
                new SeedScene("反馈目的地变更", INPUT_NONE, "已记录，请等待平台客服通知", true, false, SOURCE_INCLUDE, G_MUDIDI_BIANGENG, "机构控制：事故案件、小鹏、人保、太平洋（“事故案件”为服务类型，未并入适用客户，如需按事故单限制请加服务类型）"),
                new SeedScene("反馈目的地变更", INPUT_NONE, "已记录，请输入正确地址", false, false, SOURCE_ALL, G_NONE, "机构控制：其他故障订单（=全部客户）"))),
            new SeedSecond("报备目的地非维修单位", List.of(
                new SeedScene("报备目的地非维修单位", INPUT_NONE, "已记录，请等待平台客服通知", true, true, SOURCE_INCLUDE, G_MUDIDI_FEI, "机构控制：人保、厦门平安、太平洋"))),
            new SeedSecond("无好评照报备", List.of(
                new SeedScene("无好评照报备", INPUT_NONE, "已记录", false, false, SOURCE_ALL, G_NONE, "所有"))),
            new SeedSecond("无好评报备", List.of(
                new SeedScene("无好评报备", INPUT_NONE, "已记录", false, false, SOURCE_ALL, G_NONE, "所有"))),
            new SeedSecond("事故车报备/询问是否安排", List.of(
                new SeedScene("事故车报备/询问是否安排", INPUT_NONE, "收到，请等待平台客服确认和通知", true, true, SOURCE_ALL, G_NONE, "所有"))),
            new SeedSecond("非正常路段报备", List.of(
                new SeedScene("非正常路段报备", INPUT_NONE, "收到，请等待平台客服确认和通知", true, true, SOURCE_ALL, G_NONE, "所有"))),
            new SeedSecond("开车上板", List.of(
                new SeedScene("开车上板", INPUT_NONE, "收到，平台不建议开车上板，请做好安全措施，并留存证据", false, false, SOURCE_ALL, G_NONE, "所有"))),
            new SeedSecond("不同意签免责", List.of(
                new SeedScene("不同意签免责", INPUT_NONE, "收到，请等待平台客服确认和通知", true, true, SOURCE_ALL, G_NONE, "所有"))))),
        new SeedFirst("时效与改派", List.of(
            new SeedSecond("客户同意", List.of(
                new SeedScene("客户同意", INPUT_NONE, "已记录", false, true, SOURCE_INCLUDE, G_RENBAO, "机构控制：人保"),
                new SeedScene("客户同意", INPUT_NONE, "已记录，请先正常安排", false, true, SOURCE_EXCLUDE, G_RENBAO, "机构控制：非人保"))),
            new SeedSecond("客户等不及", List.of(
                new SeedScene("客户等不及", INPUT_NONE, "收到，请调度退回订单", false, true, SOURCE_ALL, G_NONE, null))),
            new SeedSecond("无师傅", List.of(
                new SeedScene("无师傅", INPUT_NONE, "收到，请调度退回订单", false, true, SOURCE_ALL, G_NONE, null))),
            new SeedSecond("地址、目的地问题要求改派其他服务商", List.of(
                new SeedScene("地址、目的地问题要求改派其他服务商", INPUT_NONE, "收到，请调度退回订单", false, true, SOURCE_ALL, G_NONE, null))))),
        new SeedFirst("订单取消", List.of(
            new SeedSecond("车主取消（车辆故障恢复、由其他方安排等）", List.of(
                new SeedScene("车主取消（车辆故障恢复、由其他方安排等）", INPUT_NONE, "收到，平台客服将在核实后取消", false, true, SOURCE_ALL, G_NONE, null))),
            new SeedSecond("事故车，已说服客户取消故障订单", List.of(
                new SeedScene("事故车，已说服客户取消故障订单", INPUT_NONE, "收到，平台客服将在核实后取消", false, true, SOURCE_ALL, G_NONE, null))),
            new SeedSecond("订单重复", List.of(
                new SeedScene("订单重复", INPUT_NONE, "收到，平台客服将在核实后取消", false, true, SOURCE_ALL, G_NONE, null))),
            new SeedSecond("非正常路段客户同意取消订单（高速、高架）", List.of(
                new SeedScene("非正常路段客户同意取消订单（高速、高架）", INPUT_NONE, "收到，平台客服将在核实后取消", false, true, SOURCE_ALL, G_NONE, null))),
            new SeedSecond("车主等不及同意取消", List.of(
                new SeedScene("车主等不及同意取消", INPUT_NONE, "收到，平台客服将在核实后取消", false, true, SOURCE_ALL, G_NONE, null))),
            new SeedSecond("车主希望改时间，先取消", List.of(
                new SeedScene("车主希望改时间，先取消", INPUT_NONE, "收到，平台客服将在核实后取消", false, true, SOURCE_ALL, G_NONE, null))),
            new SeedSecond("车牌号报错，客户同意取消", List.of(
                new SeedScene("车牌号报错，客户同意取消", INPUT_NONE, "收到，平台客服将在核实后取消", false, true, SOURCE_ALL, G_NONE, null))),
            new SeedSecond("无法施救要求取消", List.of(
                new SeedScene("无法施救要求取消", INPUT_NONE, "收到，平台客服将在核实后取消", false, true, SOURCE_ALL, G_NONE, null))))),
        new SeedFirst("转预约", List.of(
            new SeedSecond("反馈客户需要延迟安排", List.of(
                new SeedScene("反馈客户需要延迟安排", INPUT_BOOK_TIME, "收到，请自行将订单转为预约单", false, true, SOURCE_ALL, G_NONE, null))),
            new SeedSecond("报备预约", List.of(
                new SeedScene("报备预约", INPUT_BOOK_TIME, "收到，平台客服将在核实后转为预约", false, true, SOURCE_INCLUDE, G_BAOYUE, "机构控制：人保、太平洋"),
                new SeedScene("报备预约", INPUT_BOOK_TIME, "收到，请自行转预约", false, false, SOURCE_ALL, G_NONE, "机构控制：其他（=全部客户）"))))),
        new SeedFirst("照片异常", List.of(
            new SeedSecond("无故障码", List.of(
                new SeedScene("无故障码", INPUT_NONE, "已记录", true, true, SOURCE_INCLUDE, G_PINGAN, "机构控制：平安订单需报备，其他机构要求需要详细整理；向甲方报备，建议采用机器人直接向甲方报备"))),
            new SeedSecond("无车牌", List.of(
                new SeedScene("无车牌", INPUT_NONE, "已记录", true, true, SOURCE_ALL, G_NONE, "Excel机构控制为空（按全部来源）；平台现把照片异常各场景限平安；向甲方报备，建议采用机器人直接向甲方报备"))),
            new SeedSecond("无行驶证", List.of(
                new SeedScene("无行驶证", INPUT_NONE, "已记录", true, true, SOURCE_ALL, G_NONE, "同上，向甲方报备，建议采用机器人直接向甲方报备"))),
            new SeedSecond("仪表盘不亮", List.of(
                new SeedScene("仪表盘不亮", INPUT_NONE, "已记录", true, true, SOURCE_ALL, G_NONE, "同上，向甲方报备，建议采用机器人直接向甲方报备"))),
            new SeedSecond("因特殊原因拍不了某种照片", List.of(
                new SeedScene("因特殊原因拍不了某种照片", INPUT_NONE, "已记录", true, true, SOURCE_ALL, G_NONE, "同上，向甲方报备，建议采用机器人直接向甲方报备"))),
            new SeedSecond("电瓶检测仪异常值报备", List.of(
                new SeedScene("电瓶检测仪异常值报备", INPUT_NONE, "已记录", true, true, SOURCE_ALL, G_NONE, "同上，向甲方报备，建议采用机器人直接向甲方报备"))),
            new SeedSecond("反馈无门头照", List.of(
                new SeedScene("反馈无门头照", INPUT_NONE, "已记录", true, true, SOURCE_ALL, G_NONE, "同上，向甲方报备，建议采用机器人直接向甲方报备"))),
            new SeedSecond("反馈其他照片异常", List.of(
                new SeedScene("反馈其他照片异常", INPUT_NONE, "已记录", true, true, SOURCE_ALL, G_NONE, "同上，向甲方报备，建议采用机器人直接向甲方报备"))))),
        new SeedFirst("转线下", List.of(
            new SeedSecond("报备为线下H5", List.of(
                new SeedScene("报备为线下H5", INPUT_NONE, "已记录，请调度自行发送H5链接", false, false, SOURCE_ALL, G_NONE, null))),
            new SeedSecond("报备为纯线下非H5", List.of(
                new SeedScene("报备为纯线下非H5", INPUT_NONE, "已记录", false, true, SOURCE_ALL, G_NONE, "系统回复Excel留空，按默认“已记录”"))),
            new SeedSecond("线下要求介入完成", List.of(
                new SeedScene("线下要求介入完成", INPUT_NONE, "收到，请调度自行介入完成", false, false, SOURCE_ALL, G_NONE, "后续处理：给供应商调度端开放权限，对线下订单给予状态介入、照片上传功能"))))),
        new SeedFirst("客户问题", List.of(
            new SeedSecond("联系不上车主", List.of(
                new SeedScene("联系不上车主", INPUT_NONE, "收到，平台客服将尝试联系处理", true, true, SOURCE_ALL, G_NONE, "客服相关操作：反馈甲方看有没有其他联系方式"))),
            new SeedSecond("反馈客户提出特殊要求", List.of(
                new SeedScene("反馈客户提出特殊要求", INPUT_NONE, "收到，平台客服将尝试联系处理，请等待客服通知", false, true, SOURCE_ALL, G_NONE, null))))),
        new SeedFirst("其他报备", List.of(
            new SeedSecond("沟通界面", List.of(
                new SeedScene("沟通界面", INPUT_NONE, "已记录", false, false, SOURCE_ALL, G_NONE, "Excel仅列“沟通界面”，其余列留空")))))
    );
}
