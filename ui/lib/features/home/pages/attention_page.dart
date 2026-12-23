import 'dart:async';
import 'dart:math' as math;
import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:go_router/go_router.dart';
import 'package:ui/core/router/go_router_manager.dart';
import 'package:ui/theme/omni_theme_palette.dart';
import 'package:ui/theme/theme_context.dart';
import 'package:ui/widgets/settings_ui.dart';

/// The native store owns all state; this page only renders its latest snapshot.
class AttentionPage extends StatelessWidget {
  const AttentionPage({super.key, this.active = true});
  final bool active;

  @override
  Widget build(BuildContext context) {
    final base = Theme.of(context);
    final dark = base.brightness == Brightness.dark;
    final primary = dark ? const Color(0xff98dec5) : const Color(0xff12624f);
    final surface = dark ? const Color(0xff19231f) : const Color(0xfffdfcf9);
    final colors = ColorScheme.fromSeed(
      seedColor: const Color(0xff235f50),
      brightness: base.brightness,
      primary: primary,
      onPrimary: dark ? const Color(0xff10352b) : Colors.white,
      primaryContainer: Color.alphaBlend(
        primary.withValues(alpha: dark ? .14 : .09),
        surface,
      ),
      onPrimaryContainer: primary,
      surface: surface,
      surfaceContainerLow: surface,
    );
    final background = dark ? const Color(0xff101915) : const Color(0xfff4f5f0);
    final palette = context.omniPalette.copyWith(
      pageBackground: background,
      surfacePrimary: colors.surface,
      surfaceSecondary: colors.surfaceContainer,
      surfaceElevated: colors.surfaceContainerHigh,
      borderSubtle: colors.outlineVariant,
      borderStrong: colors.outline,
      textPrimary: colors.onSurface,
      textSecondary: colors.onSurfaceVariant,
      textTertiary: colors.onSurfaceVariant,
      accentPrimary: colors.primary,
    );
    return Theme(
      data: base.copyWith(
        colorScheme: colors,
        extensions: [
          ...base.extensions.values.where((e) => e is! OmniThemePalette),
          palette,
        ],
        scaffoldBackgroundColor: background,
        bottomSheetTheme: base.bottomSheetTheme.copyWith(
          modalBackgroundColor: colors.surfaceContainerLow,
        ),
        dialogTheme: base.dialogTheme.copyWith(
          backgroundColor: colors.surfaceContainerLow,
        ),
        inputDecorationTheme: base.inputDecorationTheme.copyWith(
          fillColor: colors.surfaceContainer,
          labelStyle: TextStyle(color: colors.onSurfaceVariant, fontSize: 12),
          focusedBorder: OutlineInputBorder(
            borderRadius: BorderRadius.circular(10),
            borderSide: BorderSide(color: colors.primary),
          ),
        ),
        dividerTheme: DividerThemeData(
          color: colors.outlineVariant,
          thickness: .7,
          space: 1,
        ),
        chipTheme: base.chipTheme.copyWith(
          backgroundColor: colors.surfaceContainer,
          selectedColor: colors.primaryContainer,
          checkmarkColor: colors.onPrimaryContainer,
          labelStyle: TextStyle(
            color: colors.onSurfaceVariant,
            fontSize: 13,
            fontWeight: FontWeight.w600,
          ),
          secondaryLabelStyle: TextStyle(
            color: colors.onPrimaryContainer,
            fontSize: 13,
            fontWeight: FontWeight.w600,
          ),
        ),
        switchTheme: base.switchTheme.copyWith(
          trackColor: WidgetStateProperty.resolveWith((states) {
            if (states.contains(WidgetState.disabled)) {
              return colors.onSurface.withValues(alpha: .12);
            }
            return states.contains(WidgetState.selected)
                ? colors.primary
                : colors.surfaceContainerHighest;
          }),
          thumbColor: WidgetStateProperty.resolveWith((states) {
            if (states.contains(WidgetState.disabled)) {
              return colors.onSurface.withValues(alpha: .38);
            }
            return states.contains(WidgetState.selected)
                ? colors.onPrimary
                : colors.outline;
          }),
        ),
        textSelectionTheme: TextSelectionThemeData(
          cursorColor: colors.primary,
          selectionColor: colors.primary.withValues(alpha: .24),
          selectionHandleColor: colors.primary,
        ),
        textTheme: base.textTheme.apply(
          bodyColor: colors.onSurface,
          displayColor: colors.onSurface,
        ),
        navigationBarTheme: NavigationBarThemeData(
          height: 70,
          backgroundColor: colors.surface,
          elevation: 0,
          indicatorColor: colors.primary.withValues(alpha: .12),
          labelTextStyle: WidgetStateProperty.resolveWith(
            (states) => TextStyle(
              fontSize: 12,
              fontWeight: states.contains(WidgetState.selected)
                  ? FontWeight.w700
                  : FontWeight.w500,
              color: states.contains(WidgetState.selected)
                  ? colors.primary
                  : colors.onSurfaceVariant,
            ),
          ),
        ),
      ),
      child: _AttentionContent(active: active),
    );
  }
}

class _AttentionContent extends StatefulWidget {
  const _AttentionContent({required this.active});
  final bool active;

  @override
  State<_AttentionContent> createState() => _AttentionPageState();
}

class _AttentionPageState extends State<_AttentionContent>
    with WidgetsBindingObserver, RouteAware {
  static const channel = MethodChannel('omni/attention');
  Map<String, dynamic>? data;
  String? error;
  Timer? poll;
  Timer? clockTick;
  int section = 0;
  bool visible = true;
  bool resumed = true;
  bool inFlight = false;
  int mutations = 0;
  int generation = 0;
  bool _pendingRouteChecked = false;
  ModalRoute<void>? route;
  bool get shouldPoll => widget.active && visible && resumed;
  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    resumed =
        WidgetsBinding.instance.lifecycleState == null ||
        WidgetsBinding.instance.lifecycleState == AppLifecycleState.resumed;
    syncPolling();
  }

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    final next = ModalRoute.of<void>(context);
    if (next != route) {
      if (route != null) GoRouterManager.routeObserver.unsubscribe(this);
      route = next;
      if (next != null) GoRouterManager.routeObserver.subscribe(this, next);
    }
  }

  void syncPolling() {
    poll?.cancel();
    clockTick?.cancel();
    poll = null;
    if (shouldPoll) {
      refresh();
      clockTick = Timer.periodic(const Duration(seconds: 1), (_) {
        if (mounted && focus['status'] == 'running') setState(() {});
      });
      poll = Timer.periodic(const Duration(seconds: 5), (_) => refresh());
    } else {
      generation++;
    }
  }

  @override
  void didUpdateWidget(covariant _AttentionContent oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.active != oldWidget.active) syncPolling();
  }

  @override
  void didPushNext() {
    visible = false;
    syncPolling();
  }

  @override
  void didPopNext() {
    visible = true;
    syncPolling();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    resumed = state == AppLifecycleState.resumed;
    syncPolling();
  }

  @override
  void dispose() {
    generation++;
    poll?.cancel();
    clockTick?.cancel();
    GoRouterManager.routeObserver.unsubscribe(this);
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  Future<void> refresh() async {
    if (!shouldPoll || inFlight || mutations > 0) return;
    await action('snapshot', const {}, true);
  }

  Future<void> action(
    String name, [
    Map<String, dynamic> args = const {},
    bool quiet = false,
  ]) async {
    final request = ++generation;
    if (quiet) {
      inFlight = true;
    } else {
      mutations++;
    }
    try {
      final result = await channel.invokeMethod<String>(name, jsonEncode(args));
      if (!mounted || request != generation) return;
      final decoded = Map<String, dynamic>.from(jsonDecode(result!) as Map);
      setState(() {
        data = decoded;
        error = null;
      });
      if (!_pendingRouteChecked && name == 'snapshot') {
        final pending =
            (decoded['companion'] as Map?)?['pendingRoute'] as String? ?? '';
        if (pending.isNotEmpty) {
          _pendingRouteChecked = true;
          unawaited(_consumeAndOpenPendingRoute(pending));
        }
      }
    } catch (e) {
      if (!mounted || request != generation) return;
      final message = e is PlatformException
          ? (e.message ?? '操作失败')
          : '无法连接本地注意力服务';
      setState(() => error = message);
      if (!quiet) {
        ScaffoldMessenger.of(context)
            .showSnackBar(SnackBar(content: Text(message)));
      }
    } finally {
      if (quiet) {
        inFlight = false;
        if (request != generation && shouldPoll) unawaited(refresh());
      } else {
        mutations--;
        if (request != generation && shouldPoll) unawaited(refresh());
      }
    }
  }

  Map<String, dynamic> get companion =>
      Map<String, dynamic>.from(data?['companion'] as Map? ?? {});

  Future<void> _consumeAndOpenPendingRoute(String pending) async {
    await action('companion_consume_route', const {}, true);
    if (!mounted) return;
    context.push(pending);
  }

  Future<void> _openCompanionChat() async {
    await action('companion_open');
    if (!mounted || error != null) return;
    final routePath = data?['companionRoute'] as String? ?? '';
    final convId = (companion['conversationId'] as num? ?? 0).toInt();
    final target = routePath.isNotEmpty
        ? routePath
        : convId > 0
        ? '/home/chat?conversationId=$convId&mode=agent&agentId=deepthink-acp'
        : '/home/conversations';
    context.push(target);
  }

  String _formatCompanionTime(int epochMs) {
    if (epochMs <= 0) return '';
    final dt = DateTime.fromMillisecondsSinceEpoch(epochMs);
    final hh = dt.hour.toString().padLeft(2, '0');
    final mm = dt.minute.toString().padLeft(2, '0');
    return '$hh:$mm';
  }

  Widget _companionCard(BuildContext context) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    final c = companion;
    final isRunning = c['running'] == true;
    final modelReady = c['modelReady'] == true;
    final lastText = (c['lastText'] as String? ?? '').trim();
    final lastTrigger = (c['lastTrigger'] as String? ?? '').trim();
    final lastAt = (c['lastAt'] as num? ?? 0).toInt();
    final lastError = (c['lastError'] as String? ?? '').trim();
    final meta = [
      if (lastTrigger.isNotEmpty) lastTrigger,
      if (lastAt > 0) _formatCompanionTime(lastAt),
    ].join(' · ');

    final bodyText = isRunning
        ? '正在结合今天的专注状态、待办与记忆组织消息…'
        : lastText.isNotEmpty
        ? lastText
        : lastError.isNotEmpty
        ? '上次主动提醒未完成：$lastError'
        : !modelReady
        ? '在「模型与服务商」配置 DeepSeek 或 GLM 后，我会在早中晚签到、分心或专注完成时主动来找你聊聊。'
        : '点下方「继续对话」或「聊聊现在」，我会沿同一条主对话记住你的习惯与近况，并在需要时主动轻声提醒你。';

    return _card(
      context,
      Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Icon(Icons.auto_awesome_rounded, size: 18, color: colors.primary),
              const SizedBox(width: 8),
              Expanded(
                child: Text(
                  'DeepThink 陪伴',
                  style: theme.textTheme.titleMedium?.copyWith(
                    fontWeight: FontWeight.w700,
                  ),
                ),
              ),
              if (meta.isNotEmpty)
                Text(
                  meta,
                  style: theme.textTheme.bodySmall?.copyWith(
                    color: colors.onSurfaceVariant,
                  ),
                ),
            ],
          ),
          const SizedBox(height: 8),
          Text(
            bodyText,
            style: theme.textTheme.bodyMedium?.copyWith(height: 1.45),
          ),
          const SizedBox(height: 12),
          Wrap(
            spacing: 8,
            runSpacing: 8,
            children: [
              FilledButton.tonalIcon(
                onPressed: _openCompanionChat,
                icon: const Icon(Icons.chat_bubble_outline_rounded, size: 18),
                label: const Text('继续对话'),
              ),
              OutlinedButton.icon(
                onPressed: (mode == 'paused' || isRunning)
                    ? null
                    : () => action('companion_checkin'),
                icon: const Icon(Icons.waving_hand_outlined, size: 18),
                label: const Text('聊聊现在'),
              ),
              TextButton(
                onPressed: () => context.push('/home/workspace_memory_setting'),
                child: const Text('记忆与人格'),
              ),
            ],
          ),
        ],
      ),
    );
  }

  Widget _companionSettingsCard(BuildContext context) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    final c = companion;
    final enabled = c['enabled'] != false;
    final dailyCap = (c['dailyCap'] as num? ?? 12).toInt();
    final dailyUsed = (c['dailyUsed'] as num? ?? 0).toInt();
    final cooldown = (c['cooldownMinutes'] as num? ?? 30).toInt();
    final morningHour = (c['morningHour'] as num? ?? 9).toInt();
    final middayHour = (c['middayHour'] as num? ?? 14).toInt();
    final eveningHour = (c['eveningHour'] as num? ?? 21).toInt();
    final onDistraction = c['onDistraction'] != false;
    final onFocusComplete = c['onFocusComplete'] != false;
    final onUrgentNotice = c['onUrgentNotice'] != false;
    final reasoningEffort = (c['reasoningEffort'] as String? ?? 'default')
        .trim();

    return _card(
      context,
      Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          SwitchListTile(
            contentPadding: EdgeInsets.zero,
            title: const Text('开启 AI 主动陪伴'),
            subtitle: Text(
              c['modelReady'] == true
                  ? '今日已主动发言 $dailyUsed / $dailyCap 次'
                  : '尚未配置模型，请先在「模型与服务商」设置',
            ),
            value: enabled,
            onChanged: (v) => action('companion_config', {'enabled': v}),
          ),
          const Divider(height: 1),
          const SizedBox(height: 8),
          Text(
            '默认思考强度',
            style: theme.textTheme.bodyMedium?.copyWith(
              fontWeight: FontWeight.w600,
            ),
          ),
          const SizedBox(height: 4),
          Text(
            '默认跟随所选模型自身行为；单次对话也可在聊天页内单独切换。',
            style: theme.textTheme.bodySmall?.copyWith(
              color: colors.onSurfaceVariant,
            ),
          ),
          const SizedBox(height: 8),
          Wrap(
            spacing: 8,
            runSpacing: 6,
            children: [
              for (final option in const [
                ('default', '默认'),
                ('none', '关闭'),
                ('low', '低'),
                ('medium', '中'),
                ('high', '高'),
                ('max', '最高'),
              ])
                ChoiceChip(
                  label: Text(option.$2),
                  selected: reasoningEffort == option.$1,
                  onSelected: (_) => action('companion_config', {
                    'reasoningEffort': option.$1,
                  }),
                ),
            ],
          ),
          const SizedBox(height: 8),
          if (enabled) ...[
            const Divider(height: 1),
            SwitchListTile(
              contentPadding: EdgeInsets.zero,
              title: const Text('分心超时 AI 提醒'),
              value: onDistraction,
              onChanged: (v) =>
                  action('companion_config', {'onDistraction': v}),
            ),
            const Divider(),
            SwitchListTile(
              contentPadding: EdgeInsets.zero,
              title: const Text('专注结束 AI 衔接'),
              value: onFocusComplete,
              onChanged: (v) =>
                  action('companion_config', {'onFocusComplete': v}),
            ),
            const Divider(),
            SwitchListTile(
              contentPadding: EdgeInsets.zero,
              title: const Text('重要通知隐私摘要提醒'),
              subtitle: const Text('不发送原始通知正文'),
              value: onUrgentNotice,
              onChanged: (v) =>
                  action('companion_config', {'onUrgentNotice': v}),
            ),
            const Divider(),
            const SizedBox(height: 14),
            Text(
              '定时签到',
              style: theme.textTheme.bodySmall?.copyWith(
                color: colors.onSurfaceVariant,
              ),
            ),
            const SizedBox(height: 6),
            Wrap(
              spacing: 8,
              runSpacing: 6,
              children: [
                FilterChip(
                  label: const Text('晨间 09:00'),
                  selected: morningHour >= 0,
                  onSelected: (sel) =>
                      action('companion_config', {'morningHour': sel ? 9 : -1}),
                ),
                FilterChip(
                  label: const Text('午间 14:00'),
                  selected: middayHour >= 0,
                  onSelected: (sel) =>
                      action('companion_config', {'middayHour': sel ? 14 : -1}),
                ),
                FilterChip(
                  label: const Text('晚间 21:00'),
                  selected: eveningHour >= 0,
                  onSelected: (sel) => action('companion_config', {
                    'eveningHour': sel ? 21 : -1,
                  }),
                ),
              ],
            ),
            const SizedBox(height: 10),
            Text(
              '每日主动上限（次）',
              style: theme.textTheme.bodySmall?.copyWith(
                color: colors.onSurfaceVariant,
              ),
            ),
            const SizedBox(height: 6),
            Wrap(
              spacing: 8,
              children: [
                for (final cap in [3, 6, 12, 20, 30])
                  ChoiceChip(
                    label: Text('$cap'),
                    selected: dailyCap == cap,
                    onSelected: (_) =>
                        action('companion_config', {'dailyCap': cap}),
                  ),
              ],
            ),
            const SizedBox(height: 10),
            Text(
              '事件冷却间隔（分钟）',
              style: theme.textTheme.bodySmall?.copyWith(
                color: colors.onSurfaceVariant,
              ),
            ),
            const SizedBox(height: 6),
            Wrap(
              spacing: 8,
              children: [
                for (final m in [15, 30, 60])
                  ChoiceChip(
                    label: Text('$m 分钟'),
                    selected: cooldown == m,
                    onSelected: (_) =>
                        action('companion_config', {'cooldownMinutes': m}),
                  ),
              ],
            ),
          ],
        ],
      ),
    );
  }

  Map<String, dynamic> get focus =>
      Map<String, dynamic>.from(data?['focus'] as Map? ?? {});
  Map<String, dynamic> get rules =>
      Map<String, dynamic>.from(data?['rules'] as Map? ?? {});
  List<dynamic> list(String key) => data?[key] as List? ?? [];
  String get mode => data?['mode'] as String? ?? 'normal';
  String get modeName =>
      {
        'normal': '自动计划',
        'manual': '手动计划',
        'free': '自由模式',
        'vacation': '休假中',
        'paused': '已暂停',
      }[mode] ??
      mode;

  Widget _settingsGroup(List<Widget> children, {String? title}) =>
      OmniSettingsGroup(
        title: title,
        translateTitle: false,
        dividerIndent: 16,
        dividerEndIndent: 16,
        borderRadius: 16,
        children: children,
      );

  Widget _settingsSheet(
    BuildContext context,
    String title,
    List<Widget> children,
  ) => SafeArea(
    child: SingleChildScrollView(
      padding: EdgeInsets.fromLTRB(
        20,
        0,
        20,
        20 + MediaQuery.viewInsetsOf(context).bottom,
      ),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Text(title, style: Theme.of(context).textTheme.titleLarge),
          const SizedBox(height: 16),
          ...children,
        ],
      ),
    ),
  );

  Future<void> chooseMode() async {
    final selected = await showModalBottomSheet<String>(
      context: context,
      isScrollControlled: true,
      useSafeArea: true,
      showDragHandle: true,
      builder: (c) => _settingsSheet(c, '选择计划模式', [
        _settingsGroup([
          for (final item in [
            ('normal', '自动计划', '允许自动执行计划'),
            ('manual', '手动计划', '执行前由你确认'),
            ('free', '自由模式', '保留统计，停止计划提醒与干预'),
          ])
            ListTile(
              title: Text(item.$2),
              subtitle: Text(item.$3),
              selected: mode == item.$1,
              trailing: mode == item.$1 ? const Icon(Icons.check) : null,
              onTap: () => Navigator.pop(c, item.$1),
            ),
        ]),
      ]),
    );
    if (selected != null) await action('plan_set_mode', {'mode': selected});
  }

  Future<void> vacation({bool pause = false}) async {
    int? until;
    bool auto = true;
    int? preset;
    final result = await showModalBottomSheet<(int, bool)>(
      context: context,
      isScrollControlled: true,
      useSafeArea: true,
      showDragHandle: true,
      builder: (c) => StatefulBuilder(
        builder: (c, set) => _settingsSheet(c, pause ? '暂停计划' : '休假时间', [
          Wrap(
            spacing: 8,
            runSpacing: 6,
            children: [
              for (final option in [
                ('30 分钟', 30),
                ('1 小时', 60),
                ('2 小时', 120),
                ('4 小时', 240),
                ('今天结束', -1),
                for (var i = 1; i <= 7; i++) ('$i 天', i * 1440),
                ('无限期', 0),
              ])
                ChoiceChip(
                  label: Text(option.$1),
                  selected: preset == option.$2,
                  onSelected: (_) {
                    final now = DateTime.now();
                    final end = switch (option.$2) {
                      -1 => DateTime(now.year, now.month, now.day + 1),
                      0 => null,
                      final minutes => now.add(Duration(minutes: minutes)),
                    };
                    set(() {
                      preset = option.$2;
                      until = end?.millisecondsSinceEpoch ?? 0;
                      if (end == null) auto = false;
                    });
                  },
                ),
            ],
          ),
          const SizedBox(height: 16),
          _settingsGroup([
            ListTile(
              leading: const Icon(Icons.event_outlined),
              title: const Text('自定义日期和时间'),
              subtitle: until == null || until == 0
                  ? null
                  : Text(
                      '至 ${DateTime.fromMillisecondsSinceEpoch(until!).toString().substring(0, 16)}',
                    ),
              trailing: const Icon(Icons.chevron_right),
              onTap: () async {
                final now = DateTime.now();
                final day = await showDatePicker(
                  context: c,
                  firstDate: now,
                  lastDate: now.add(const Duration(days: 3650)),
                  initialDate: now,
                );
                if (day == null || !c.mounted) return;
                final time = await showTimePicker(
                  context: c,
                  initialTime: TimeOfDay.fromDateTime(now),
                );
                if (time == null || !c.mounted) return;
                set(() {
                  preset = null;
                  until = DateTime(
                    day.year,
                    day.month,
                    day.day,
                    time.hour,
                    time.minute,
                  ).millisecondsSinceEpoch;
                });
              },
            ),
            SwitchListTile(
              title: const Text('到期自动恢复'),
              value: auto,
              subtitle: until == 0 ? const Text('无限期需要手动恢复') : null,
              onChanged: until == 0 ? null : (v) => set(() => auto = v),
            ),
          ]),
          const SizedBox(height: 16),
          FilledButton(
            onPressed: until == null
                ? null
                : () => Navigator.pop(c, (until!, auto)),
            child: const Text('确认'),
          ),
        ]),
      ),
    );
    if (result != null) {
      await action(pause ? 'plan_pause' : 'vacation_start', {
        'until': result.$1,
        'autoResume': result.$2,
      });
    }
  }

  Future<void> editTodo([Map<String, dynamic>? todo]) async {
    var title = todo?['title'] as String? ?? '';
    int priority = todo?['priority'] as int? ?? 2,
        minutes = todo?['minutes'] as int? ?? 25;
    int due = todo?['dueAt'] as int? ?? 0;
    final result = await showDialog<Map<String, dynamic>>(
      context: context,
      builder: (c) => StatefulBuilder(
        builder: (c, set) => AlertDialog(
          title: Text(todo == null ? '新建待办' : '编辑待办'),
          content: SingleChildScrollView(
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                TextFormField(
                  initialValue: title,
                  onChanged: (v) => title = v,
                  autofocus: true,
                  decoration: const InputDecoration(labelText: '要做什么？'),
                ),
                DropdownButtonFormField<int>(
                  initialValue: priority,
                  decoration: const InputDecoration(labelText: '优先级'),
                  items: const [
                    DropdownMenuItem(value: 1, child: Text('低')),
                    DropdownMenuItem(value: 2, child: Text('中')),
                    DropdownMenuItem(value: 3, child: Text('高')),
                  ],
                  onChanged: (v) => set(() => priority = v!),
                ),
                DropdownButtonFormField<int>(
                  initialValue: [15, 25, 30, 45, 60, 90].contains(minutes)
                      ? minutes
                      : 25,
                  decoration: const InputDecoration(labelText: '预计专注时间'),
                  items: [
                    for (final n in [15, 25, 30, 45, 60, 90])
                      DropdownMenuItem(value: n, child: Text('$n 分钟')),
                  ],
                  onChanged: (v) => minutes = v!,
                ),
                ListTile(
                  contentPadding: EdgeInsets.zero,
                  title: Text(
                    due == 0
                        ? '设置截止时间'
                        : DateTime.fromMillisecondsSinceEpoch(due)
                              .toString()
                              .substring(0, 16),
                  ),
                  trailing: due == 0
                      ? const Icon(Icons.event)
                      : IconButton(
                          icon: const Icon(Icons.close),
                          onPressed: () => set(() => due = 0),
                        ),
                  onTap: () async {
                    final now = DateTime.now();
                    final day = await showDatePicker(
                      context: c,
                      initialDate: now,
                      firstDate: now,
                      lastDate: now.add(const Duration(days: 3650)),
                    );
                    if (day == null || !c.mounted) return;
                    final time = await showTimePicker(
                      context: c,
                      initialTime: TimeOfDay.fromDateTime(now),
                    );
                    if (time != null) {
                      set(
                        () => due = DateTime(
                          day.year,
                          day.month,
                          day.day,
                          time.hour,
                          time.minute,
                        ).millisecondsSinceEpoch,
                      );
                    }
                  },
                ),
              ],
            ),
          ),
          actions: [
            TextButton(
              onPressed: () => Navigator.pop(c),
              child: const Text('取消'),
            ),
            FilledButton(
              onPressed: () {
                if (title.trim().isNotEmpty) {
                  Navigator.pop(c, {
                    'title': title.trim(),
                    'priority': priority,
                    'minutes': minutes,
                    'dueAt': due,
                    if (todo != null) 'id': todo['id'],
                  });
                }
              },
              child: const Text('保存'),
            ),
          ],
        ),
      ),
    );
    if (result != null) {
      await action(todo == null ? 'todo_create' : 'todo_update', result);
    }
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    body: _body(context),
    bottomNavigationBar: NavigationBar(
      selectedIndex: section,
      onDestinationSelected: (i) => setState(() => section = i),
      destinations: const [
        NavigationDestination(icon: Icon(Icons.wb_sunny_outlined), label: '今日'),
        NavigationDestination(icon: Icon(Icons.timelapse_rounded), label: '专注'),
        NavigationDestination(icon: Icon(Icons.checklist_rounded), label: '任务'),
        NavigationDestination(icon: Icon(Icons.bar_chart_rounded), label: '洞察'),
        NavigationDestination(
          icon: Icon(Icons.auto_awesome_outlined),
          label: 'Agent',
        ),
      ],
    ),
  );

  String get pauseDescription {
    final until = (data?['until'] as num? ?? 0).toInt();
    if (until == 0) return '无限期 · 手动恢复';
    final end = DateTime.fromMillisecondsSinceEpoch(until);
    if (end.isBefore(DateTime.now())) return '期限已到 · 等待你恢复';
    final method = data?['autoResume'] == true ? '到期自动恢复' : '手动恢复';
    return '至 ${end.toString().substring(0, 16)} · $method';
  }

  Widget _body(BuildContext context) {
    final theme = Theme.of(context), color = theme.colorScheme;
    final now = DateTime.now();
    final heading = ['DeepThink', '专注计时', '我的任务', '专注洞察', '我的助手'][section];
    if (data == null) {
      return Center(
        child: error == null
            ? const CircularProgressIndicator()
            : Column(
                mainAxisSize: MainAxisSize.min,
                children: [
                  Text(error!),
                  TextButton(onPressed: refresh, child: const Text('重试')),
                ],
              ),
      );
    }
    final f = focus;
    final status = f['status'] ?? 'idle';
    final remaining = status == 'running'
        ? ((f['endAt'] as num? ?? 0).toInt() -
                  DateTime.now().millisecondsSinceEpoch)
              .clamp(0, 86400000)
        : (f['remainingMs'] as num? ?? 0).toInt();
    final seconds = (remaining / 1000).ceil();
    final clock =
        '${(seconds ~/ 60).toString().padLeft(2, '0')}:${(seconds % 60).toString().padLeft(2, '0')}';
    return SafeArea(
      bottom: false,
      child: RefreshIndicator(
        onRefresh: refresh,
        child: ListView(
          key: ValueKey(section),
          physics: const AlwaysScrollableScrollPhysics(),
          padding: EdgeInsets.fromLTRB(
            20,
            20,
            20,
            MediaQuery.paddingOf(context).bottom + 32,
          ),
          children: [
            Row(
              children: [
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        heading,
                        style: theme.textTheme.headlineMedium?.copyWith(
                          fontWeight: FontWeight.w700,
                          letterSpacing: -.6,
                        ),
                      ),
                      const SizedBox(height: 5),
                      Text(
                        '${now.month} 月 ${now.day} 日   星期${'一二三四五六日'[now.weekday - 1]}',
                        style: theme.textTheme.bodyMedium?.copyWith(
                          color: color.onSurfaceVariant,
                        ),
                      ),
                    ],
                  ),
                ),
                IconButton(
                  tooltip: '守护规则与权限',
                  onPressed: settings,
                  icon: const Icon(Icons.tune_rounded),
                ),
                IconButton.filledTonal(
                  tooltip: '打开对话',
                  onPressed: _openCompanionChat,
                  icon: const Icon(Icons.forum_outlined),
                ),
              ],
            ),
            const SizedBox(height: 20),
            if (error != null)
              MaterialBanner(
                content: Text(error!),
                actions: [
                  TextButton(onPressed: refresh, child: const Text('重试')),
                ],
              ),
            if (section == 0 &&
                data?['proposal'] is Map &&
                (data!['proposal'] as Map)['id'] is String &&
                ((data!['proposal'] as Map)['message'] as String? ?? '')
                    .isNotEmpty) ...[
              _card(
                context,
                Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text('待确认建议', style: theme.textTheme.titleMedium),
                    const SizedBox(height: 8),
                    Text((data!['proposal'] as Map)['message'] as String),
                    const SizedBox(height: 8),
                    const Text('建议有效期为 10 分钟'),
                    Wrap(
                      spacing: 8,
                      children: [
                        FilledButton(
                          onPressed: () => action('proposal_accept', {
                            'id': (data!['proposal'] as Map)['id'],
                          }),
                          child: const Text('确认执行'),
                        ),
                        TextButton(
                          onPressed: () => action('proposal_reject', {
                            'id': (data!['proposal'] as Map)['id'],
                          }),
                          child: const Text('忽略'),
                        ),
                      ],
                    ),
                  ],
                ),
              ),
              const SizedBox(height: 16),
            ],
            if (section == 0 &&
                (data?['suggestion'] as String? ?? '').isNotEmpty)
              Padding(
                padding: const EdgeInsets.only(bottom: 16),
                child: Text(data!['suggestion'] as String),
              ),
            if (section == 0 || section == 1) ...[
              _focusPanel(
                context,
                f,
                status as String,
                clock,
                remaining.toInt(),
              ),
            ],
            if (section == 1) ...[
              const SizedBox(height: 18),
              _heading(context, '本轮设置'),
              _card(
                context,
                Column(
                  children: [
                    if (status == 'idle' &&
                        mode != 'vacation' &&
                        mode != 'paused')
                      Wrap(
                        spacing: 10,
                        children: [
                          for (final n in [15, 45, 60])
                            ActionChip(
                              label: Text('$n 分钟'),
                              onPressed: () => action('focus_start', {
                                'minutes': n,
                                'kind': 'work',
                                'title': '专注',
                              }),
                            ),
                        ],
                      ),
                    ListTile(
                      contentPadding: EdgeInsets.zero,
                      leading: const Icon(Icons.shield_outlined),
                      title: const Text('守护规则与权限'),
                      subtitle: Text(
                        mode == 'paused'
                            ? '已完全暂停'
                            : data?['monitor'] == true
                            ? '已开启守护 · 可调整提醒强度'
                            : '守护未开启 · 可单独计时',
                      ),
                      trailing: const Icon(Icons.chevron_right),
                      onTap: settings,
                    ),
                    if (data?['postGranted'] != true)
                      ListTile(
                        contentPadding: EdgeInsets.zero,
                        leading: const Icon(Icons.notifications_off_outlined),
                        title: const Text('允许计时结束提醒'),
                        subtitle: const Text('未授权时，后台提醒可能无法显示'),
                        onTap: () => action('permission', {'type': 'post'}),
                      ),
                    if (data?['usageGranted'] == true && mode != 'paused')
                      ListTile(
                        contentPadding: EdgeInsets.zero,
                        leading: const Icon(Icons.apps_rounded),
                        title: const Text('设置可用和容易分心的应用'),
                        trailing: const Icon(Icons.chevron_right),
                        onTap: apps,
                      ),
                  ],
                ),
              ),
            ],
            if (section == 0 || section == 1) ...[
              const SizedBox(height: 18),
              _heading(
                context,
                '计划与节奏',
                trailing: TextButton.icon(
                  onPressed: chooseMode,
                  label: Text(modeName),
                  icon: const Icon(Icons.expand_more, size: 18),
                ),
              ),
              _card(
                context,
                Column(
                  children: [
                    ListTile(
                      contentPadding: EdgeInsets.zero,
                      leading: const Icon(Icons.beach_access_outlined),
                      title: Text(mode == 'vacation' ? '结束休假' : '休假'),
                      subtitle: Text(
                        mode == 'vacation' ? pauseDescription : '为自己留出不被打扰的时间',
                      ),
                      trailing: const Icon(Icons.chevron_right),
                      onTap: () => mode == 'vacation'
                          ? action('vacation_end')
                          : vacation(),
                    ),
                    const Divider(height: 1),
                    ListTile(
                      contentPadding: EdgeInsets.zero,
                      leading: Icon(
                        mode == 'paused'
                            ? Icons.play_circle_outline
                            : Icons.pause_circle_outline,
                      ),
                      title: Text(mode == 'paused' ? '恢复计划' : '一键暂停'),
                      subtitle: Text(
                        mode == 'paused'
                            ? pauseDescription
                            : '暂停期间停止自动执行与注意力监测',
                      ),
                      onTap: () => mode == 'paused'
                          ? action('plan_resume')
                          : action('plan_pause', {
                              'until': 0,
                              'autoResume': false,
                            }),
                    ),
                    if (mode != 'paused')
                      ListTile(
                        contentPadding: EdgeInsets.zero,
                        leading: const Icon(Icons.timer_outlined),
                        title: const Text('定时完全暂停'),
                        subtitle: const Text('设置暂停期限和恢复方式'),
                        onTap: () => vacation(pause: true),
                      ),
                  ],
                ),
              ),
            ],
            if (section == 0) ...[
              const SizedBox(height: 20),
              _companionCard(context),
            ],
            if (section == 0 || section == 2) ...[
              const SizedBox(height: 24),
              _heading(
                context,
                '待办',
                trailing: TextButton.icon(
                  onPressed: () => editTodo(),
                  icon: const Icon(Icons.add),
                  label: const Text('添加'),
                ),
              ),
              _card(
                context,
                list('todos').isEmpty
                    ? const Padding(
                        padding: EdgeInsets.symmetric(vertical: 16),
                        child: Center(child: Text('还没有待办，给今天留些空间。')),
                      )
                    : Column(
                        children: [
                          for (final raw in list('todos'))
                            Builder(
                              builder: (context) {
                                final t = Map<String, dynamic>.from(raw as Map);
                                return ListTile(
                                  contentPadding: EdgeInsets.zero,
                                  leading: Checkbox(
                                    value: t['done'] == true,
                                    onChanged: (_) => action('todo_update', {
                                      'id': t['id'],
                                      'done': t['done'] != true,
                                    }),
                                  ),
                                  title: Text(
                                    '${t['title']}',
                                    style: TextStyle(
                                      decoration: t['done'] == true
                                          ? TextDecoration.lineThrough
                                          : null,
                                    ),
                                  ),
                                  subtitle: Text(
                                    '${{1: '低', 2: '中', 3: '高'}[t['priority']] ?? '中'}优先级${(t['dueAt'] as num? ?? 0) > 0 ? ' · ${DateTime.fromMillisecondsSinceEpoch((t['dueAt'] as num).toInt()).toString().substring(0, 16)}' : ''}',
                                  ),
                                  onTap: () => editTodo(t),
                                  trailing: PopupMenuButton<String>(
                                    onSelected: (v) {
                                      if (v == 'start') {
                                        action('focus_start', {
                                          'taskId': t['id'],
                                          'title': t['title'],
                                          'minutes': t['minutes'],
                                          'kind': 'work',
                                        });
                                      }
                                      if (v == 'delete') {
                                        action('todo_delete', {'id': t['id']});
                                      }
                                    },
                                    itemBuilder: (_) => [
                                      const PopupMenuItem(
                                        value: 'start',
                                        child: Text('开始专注'),
                                      ),
                                      const PopupMenuItem(
                                        value: 'delete',
                                        child: Text('删除'),
                                      ),
                                    ],
                                  ),
                                );
                              },
                            ),
                        ],
                      ),
              ),
            ],
            if (section == 3) ...[
              const SizedBox(height: 24),
              _heading(context, '今日洞察'),
              _card(
                context,
                Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      '${data?['todayMinutes'] ?? 0} 分钟',
                      style: theme.textTheme.headlineMedium,
                    ),
                    Text(
                      '专注 ${data?['todayCount'] ?? 0} 次 · 提醒 ${data?['todayNudges'] ?? 0} 次',
                    ),
                    if ((data?['suggestion'] as String? ?? '').isNotEmpty)
                      Padding(
                        padding: const EdgeInsets.only(top: 12),
                        child: Text(data!['suggestion'] as String),
                      ),
                    if (list('week').isNotEmpty) ...[
                      const SizedBox(height: 18),
                      Text('最近七天', style: theme.textTheme.titleSmall),
                      const SizedBox(height: 8),
                      for (final entry in list('week'))
                        Builder(
                          builder: (context) {
                            final day = Map<String, dynamic>.from(entry as Map);
                            final minutes = (day['minutes'] as num? ?? 0)
                                .toDouble();
                            return Padding(
                              padding: const EdgeInsets.symmetric(vertical: 3),
                              child: Row(
                                children: [
                                  SizedBox(
                                    width: 52,
                                    child: Text(
                                      '${day['date']}'.substring(5),
                                      style: theme.textTheme.labelSmall,
                                    ),
                                  ),
                                  Expanded(
                                    child: LinearProgressIndicator(
                                      value: (minutes / 120).clamp(0, 1),
                                      minHeight: 6,
                                      borderRadius: BorderRadius.circular(4),
                                    ),
                                  ),
                                  SizedBox(
                                    width: 52,
                                    child: Text(
                                      '${minutes.toInt()} 分',
                                      textAlign: TextAlign.end,
                                      style: theme.textTheme.labelSmall,
                                    ),
                                  ),
                                ],
                              ),
                            );
                          },
                        ),
                    ],
                    const SizedBox(height: 12),
                    Text(
                      '仅在你点按复盘时，才会向已选模型发送各日专注分钟、轮数和提醒次数，不包含任务名或通知原文。',
                      style: theme.textTheme.bodySmall,
                    ),
                    Text(
                      '今日已使用 ${data?['spent'] ?? 0} / ${data?['budget'] ?? 0} 次',
                      style: theme.textTheme.bodySmall,
                    ),
                    Wrap(
                      spacing: 8,
                      children: [
                        TextButton(
                          onPressed: () =>
                              action('advice_request', {'period': 'today'}),
                          child: const Text('今日复盘'),
                        ),
                        TextButton(
                          onPressed: () =>
                              action('advice_request', {'period': 'week'}),
                          child: const Text('近 7 天复盘'),
                        ),
                      ],
                    ),
                    if ((data?['advice'] as String? ?? '').isNotEmpty)
                      Text(data!['advice'] as String),
                  ],
                ),
              ),
            ],
            if (section == 3) ...[
              const SizedBox(height: 24),
              _heading(context, '今日应用使用'),
              _card(
                context,
                Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      '当前应用：${(data?['foreground'] as String?)?.isNotEmpty == true ? data!['foreground'] : '暂无'} · 近 5 分钟切换 ${data?['switches'] ?? 0} 次',
                    ),
                    if (data?['usageGranted'] != true)
                      const Padding(
                        padding: EdgeInsets.only(top: 8),
                        child: Text('使用情况权限未授予或已撤销。'),
                      ),
                    if (list('usage').isEmpty)
                      const ListTile(
                        contentPadding: EdgeInsets.zero,
                        title: Text('暂无应用使用记录'),
                      ),
                    for (final raw in list('usage'))
                      Builder(
                        builder: (_) {
                          final app = Map<String, dynamic>.from(raw as Map);
                          final ms = (app['ms'] as num? ?? 0).toInt();
                          return ListTile(
                            contentPadding: EdgeInsets.zero,
                            title: Text('${app['name']}'),
                            subtitle: Text(
                              '使用 ${ms ~/ 60000} 分钟 · 打开 ${app['opens'] ?? 0} 次',
                            ),
                            trailing: const Icon(Icons.chevron_right),
                            onTap: () =>
                                editApp('${app['pkg']}', '${app['name']}'),
                          );
                        },
                      ),
                  ],
                ),
              ),
            ],
            if (section == 3) ...[
              const SizedBox(height: 24),
              _heading(context, '通知摘要'),
              _card(
                context,
                Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Row(
                      children: [
                        Expanded(
                          child: Text(data?['digest'] as String? ?? '暂无待查看的通知'),
                        ),
                        TextButton(
                          onPressed: clearNotifications,
                          child: const Text('清空历史'),
                        ),
                      ],
                    ),
                    for (final raw in list('notifications'))
                      Builder(
                        builder: (context) {
                          final n = Map<String, dynamic>.from(raw as Map);
                          return ListTile(
                            contentPadding: EdgeInsets.zero,
                            title: Text(
                              '${n['name']} · ${n['category'] ?? '通知'}',
                            ),
                            subtitle: const Text('点按在本机查看详情'),
                            onTap: () => notificationDetail(n),
                            trailing: TextButton(
                              onPressed: () => confirmNotification(n),
                              child: const Text('转待办'),
                            ),
                          );
                        },
                      ),
                  ],
                ),
              ),
            ],
            if (section == 3) ...[
              const SizedBox(height: 24),
              _heading(context, '守护与隐私'),
              _card(
                context,
                Column(
                  children: [
                    SwitchListTile(
                      contentPadding: EdgeInsets.zero,
                      title: const Text('注意力守护'),
                      subtitle: Text(
                        '设置：${data?['monitor'] == true ? '已开启' : '已关闭'} · 服务：${data?['serviceRunning'] == true ? '运行中' : '未运行'}${data?['usageGranted'] == true ? '' : ' · 使用情况权限缺失'}',
                      ),
                      value: data?['monitor'] == true,
                      onChanged: (v) => action('monitor_set', {'enabled': v}),
                    ),
                    if ([
                      ('usageGranted', '使用情况'),
                      ('listenerGranted', '通知读取'),
                      ('postGranted', '通知发送'),
                      ('batteryExempt', '电池优化豁免'),
                      ('overlayGranted', '悬浮窗'),
                      ('alarmGranted', '精确计时'),
                    ].any((p) => data?[p.$1] != true))
                      Padding(
                        padding: const EdgeInsets.only(bottom: 8),
                        child: Text(
                          '未授予或已撤销：${[
                            for (final p in [('usageGranted', '使用情况'), ('listenerGranted', '通知读取'), ('postGranted', '通知发送'), ('batteryExempt', '电池优化豁免'), ('overlayGranted', '悬浮窗'), ('alarmGranted', '精确计时')])
                              if (data?[p.$1] != true) p.$2,
                          ].join('、')}',
                          style: theme.textTheme.bodySmall,
                        ),
                      ),
                    if (data?['monitor'] == true &&
                        data?['serviceRunning'] != true)
                      ListTile(
                        contentPadding: EdgeInsets.zero,
                        title: const Text('重新启动守护'),
                        subtitle: const Text('检查权限后尝试重新启动'),
                        onTap: () => action('monitor_set', {'enabled': true}),
                      ),
                    ListTile(
                      contentPadding: EdgeInsets.zero,
                      title: const Text('守护规则与权限'),
                      trailing: const Icon(Icons.chevron_right),
                      onTap: () => settings(),
                    ),
                    ListTile(
                      contentPadding: EdgeInsets.zero,
                      title: const Text('通知隐私'),
                      subtitle: const Text('按应用选择分享范围'),
                      trailing: const Icon(Icons.chevron_right),
                      onTap: () => privacy(),
                    ),
                  ],
                ),
              ),
            ],
            if (section == 4) ...[
              const SizedBox(height: 24),
              _heading(context, 'DeepThink 主动陪伴'),
              _companionSettingsCard(context),
              const SizedBox(height: 24),
              _heading(context, '更多'),
              _card(
                context,
                Column(
                  children: [
                    ListTile(
                      contentPadding: EdgeInsets.zero,
                      leading: const Icon(Icons.auto_awesome_outlined),
                      title: const Text('DeepThink 陪伴对话'),
                      subtitle: const Text('延续同一条对话与长期记忆'),
                      trailing: const Icon(Icons.chevron_right),
                      onTap: _openCompanionChat,
                    ),
                    ListTile(
                      contentPadding: EdgeInsets.zero,
                      leading: const Icon(Icons.forum_outlined),
                      title: const Text('全部历史对话'),
                      trailing: const Icon(Icons.chevron_right),
                      onTap: () => context.push('/home/conversations'),
                    ),
                    ListTile(
                      contentPadding: EdgeInsets.zero,
                      leading: const Icon(Icons.psychology_outlined),
                      title: const Text('长期记忆与人格'),
                      trailing: const Icon(Icons.chevron_right),
                      onTap: () =>
                          context.push('/home/workspace_memory_setting'),
                    ),
                    ListTile(
                      contentPadding: EdgeInsets.zero,
                      leading: const Icon(Icons.smart_toy_outlined),
                      title: const Text('模型与服务商'),
                      trailing: const Icon(Icons.chevron_right),
                      onTap: () => context.push('/home/model_provider_setting'),
                    ),
                    ListTile(
                      contentPadding: EdgeInsets.zero,
                      leading: const Icon(Icons.smart_toy_outlined),
                      title: const Text('Agent 设置'),
                      trailing: const Icon(Icons.chevron_right),
                      onTap: () => context.push('/home/agent_mode_setting'),
                    ),
                    ListTile(
                      contentPadding: EdgeInsets.zero,
                      leading: const Icon(Icons.timeline),
                      title: const Text('执行历史'),
                      trailing: const Icon(Icons.chevron_right),
                      onTap: () => context.push('/task/execution_history'),
                    ),
                    ListTile(
                      contentPadding: EdgeInsets.zero,
                      leading: const Icon(Icons.schedule),
                      title: const Text('定时任务'),
                      trailing: const Icon(Icons.chevron_right),
                      onTap: () => context.push('/task/scheduled_tasks'),
                    ),
                    ListTile(
                      contentPadding: EdgeInsets.zero,
                      leading: const Icon(Icons.terminal_outlined),
                      title: const Text('准备本地终端'),
                      subtitle: const Text('使用命令行工具时按需安装，可能下载运行环境'),
                      trailing: const Icon(Icons.chevron_right),
                      onTap: mode == 'paused'
                          ? null
                          : () async {
                              await action('terminal_prepare');
                              if (context.mounted && error == null) {
                                context.push('/home/termux_setting');
                              }
                            },
                    ),
                    ListTile(
                      contentPadding: EdgeInsets.zero,
                      leading: const Icon(Icons.settings_outlined),
                      title: const Text('设置'),
                      trailing: const Icon(Icons.chevron_right),
                      onTap: () => context.push('/home/settings'),
                    ),
                  ],
                ),
              ),
            ],
          ],
        ),
      ),
    );
  }

  Map<String, dynamic> get pomodoro =>
      Map<String, dynamic>.from(data?['pomodoro'] as Map? ?? const {});

  Future<void> _startWork([int? minutes]) => action('focus_start', {
    'title': '专注',
    'minutes': minutes ?? (pomodoro['workMinutes'] ?? 25),
    'kind': 'work',
  });

  static String _phaseLabel(String kind) => switch (kind) {
    'break' => '短休息',
    'long_break' => '长休息',
    _ => '专注',
  };

  Widget _focusPanel(
    BuildContext c,
    Map<String, dynamic> f,
    String status,
    String clock,
    int remaining,
  ) {
    final scheme = Theme.of(c).colorScheme;
    final text = Theme.of(c).textTheme;
    final cycle = pomodoro;
    final idle = status == 'idle';
    final protected = mode == 'paused' || mode == 'vacation';
    final running = status == 'running';
    final auto = cycle['auto'] == true;
    final completed = (cycle['completed'] as int? ?? 0).clamp(0, 4);
    final kind = idle
        ? cycle['nextKind'] as String? ?? 'work'
        : f['kind'] as String? ?? 'work';
    final resting = kind != 'work';
    final minutes = idle
        ? cycle['nextMinutes'] as int? ?? 25
        : f['minutes'] as int? ?? 25;
    final ratio = idle
        ? 0.0
        : (remaining / math.max(minutes * 60000, 1)).clamp(0.0, 1.0);
    final name = (f['title'] as String? ?? '').trim();
    final phase = _phaseLabel(kind);
    final label = protected
        ? modeName
        : idle
        ? '准备$phase'
        : running
        ? '${phase}中'
        : '计时已暂停';
    final nextKind = switch (kind) {
      'work' => completed >= 3 ? 'long_break' : 'break',
      'break' => completed >= 4 ? 'long_break' : 'work',
      _ => 'work',
    };
    final short = cycle['shortMinutes'] as int? ?? 5;
    final long = cycle['longMinutes'] as int? ?? 20;
    final nextMinutes = nextKind == 'long_break'
        ? long
        : nextKind == 'break'
        ? short
        : cycle['workMinutes'] as int? ?? 25;
    final dark = scheme.brightness == Brightness.dark;
    final accent = resting
        ? (dark ? const Color(0xff9ed9c5) : const Color(0xff176550))
        : (dark ? const Color(0xfff3af90) : const Color(0xff903c23));
    final phaseSurface = resting
        ? (dark ? const Color(0xff20362e) : const Color(0xffe7f2eb))
        : (dark ? const Color(0xff3c2c26) : const Color(0xfffaf0e9));
    final controlStyle = FilledButton.styleFrom(
      minimumSize: const Size(0, 48),
      backgroundColor: accent,
      foregroundColor: dark ? const Color(0xff211711) : Colors.white,
    );
    return Material(
      color: phaseSurface,
      shape: RoundedRectangleBorder(
        borderRadius: BorderRadius.circular(24),
        side: BorderSide(color: accent.withValues(alpha: .18)),
      ),
      child: Padding(
        padding: const EdgeInsets.fromLTRB(18, 10, 18, 16),
        child: Column(
          children: [
            Row(
              children: [
                Expanded(
                  child: Text(
                    '专注时刻',
                    style: text.titleMedium?.copyWith(
                      fontWeight: FontWeight.w700,
                    ),
                  ),
                ),
                Text(
                  auto && mode != 'free' ? '自动计时' : '手动计时',
                  style: text.bodySmall?.copyWith(color: accent),
                ),
                IconButton(
                  tooltip: '番茄钟设置',
                  onPressed: _timerSettings,
                  icon: const Icon(Icons.tune_rounded, size: 20),
                ),
              ],
            ),
            const SizedBox(height: 4),
            LayoutBuilder(
              builder: (context, constraints) {
                final diameter = math.min(204.0, constraints.maxWidth);
                return CustomPaint(
                  painter: _FocusDial(ratio, accent),
                  child: SizedBox.square(
                    dimension: diameter,
                    child: Padding(
                      padding: const EdgeInsets.symmetric(horizontal: 18),
                      child: Column(
                        mainAxisAlignment: MainAxisAlignment.center,
                        children: [
                          Text(
                            label,
                            textAlign: TextAlign.center,
                            style: text.labelLarge?.copyWith(color: accent),
                          ),
                          FittedBox(
                            fit: BoxFit.scaleDown,
                            child: Text(
                              idle
                                  ? '${minutes.toString().padLeft(2, '0')}:00'
                                  : clock,
                              style: text.displayMedium?.copyWith(
                                fontSize: 47,
                                height: 1.08,
                                fontWeight: FontWeight.w600,
                                letterSpacing: -1.8,
                                color: accent,
                                fontFeatures: const [
                                  FontFeature.tabularFigures(),
                                ],
                              ),
                            ),
                          ),
                        ],
                      ),
                    ),
                  ),
                );
              },
            ),
            const SizedBox(height: 10),
            if (!idle && !resting && name.isNotEmpty && name != '专注')
              Padding(
                padding: const EdgeInsets.only(bottom: 8),
                child: Text(name, maxLines: 2, overflow: TextOverflow.ellipsis),
              ),
            Semantics(
              label: '本组完成 $completed 个番茄钟，共 4 个',
              child: ExcludeSemantics(
                child: Column(
                  children: [
                    Row(
                      children: [
                        for (var index = 0; index < 4; index++) ...[
                          if (index > 0) const SizedBox(width: 5),
                          Expanded(
                            child: DecoratedBox(
                              decoration: BoxDecoration(
                                color: index < completed
                                    ? accent
                                    : accent.withValues(alpha: .15),
                                borderRadius: BorderRadius.circular(3),
                              ),
                              child: const SizedBox(height: 5),
                            ),
                          ),
                        ],
                      ],
                    ),
                    const SizedBox(height: 8),
                    Wrap(
                      alignment: WrapAlignment.center,
                      spacing: 20,
                      runSpacing: 3,
                      children: [
                        Text('本组 $completed / 4', style: text.bodySmall),
                        Text(
                          '今日 ${data?['todayMinutes'] ?? 0} 分钟',
                          style: text.bodySmall,
                        ),
                      ],
                    ),
                  ],
                ),
              ),
            ),
            const SizedBox(height: 12),
            if (protected)
              FilledButton.icon(
                style: controlStyle,
                onPressed: () => action('plan_resume'),
                icon: const Icon(Icons.play_arrow_rounded),
                label: const Text('恢复计划'),
              )
            else if (idle) ...[
              SizedBox(
                width: double.infinity,
                child: FilledButton.icon(
                  style: controlStyle,
                  onPressed: resting ? () => action('focus_next') : _startWork,
                  icon: const Icon(Icons.play_arrow_rounded),
                  label: Text('开始$phase'),
                ),
              ),
              Wrap(
                alignment: WrapAlignment.center,
                spacing: 6,
                children: [
                  TextButton(onPressed: customFocus, child: const Text('自定义')),
                  if (resting)
                    TextButton(onPressed: _startWork, child: const Text('跳过休息'))
                  else
                    TextButton(
                      onPressed: () => action('focus_start', {
                        'title': '短休息',
                        'minutes': short,
                        'kind': 'break',
                      }),
                      child: Text('休息 $short 分钟'),
                    ),
                ],
              ),
            ] else ...[
              if (mode != 'free')
                Padding(
                  padding: const EdgeInsets.only(bottom: 7),
                  child: Text(
                    '${auto ? '自动接续' : '下一段'} · ${_phaseLabel(nextKind)} $nextMinutes 分钟',
                    textAlign: TextAlign.center,
                    style: text.bodySmall,
                  ),
                ),
              Wrap(
                alignment: WrapAlignment.center,
                spacing: 12,
                runSpacing: 8,
                children: [
                  FilledButton.icon(
                    style: controlStyle,
                    onPressed: () =>
                        action(running ? 'focus_pause' : 'focus_resume'),
                    icon: Icon(
                      running ? Icons.pause_rounded : Icons.play_arrow_rounded,
                    ),
                    label: Text(running ? '暂停' : '继续'),
                  ),
                  OutlinedButton(
                    onPressed: () => action('focus_stop'),
                    child: const Text('结束'),
                  ),
                ],
              ),
            ],
          ],
        ),
      ),
    );
  }

  Future<void> _timerSettings() async {
    final cycle = pomodoro;
    var auto = cycle['auto'] == true;
    var alert = cycle['alert'] as String? ?? 'both';
    const profiles = [
      ('both', '声音与振动', Icons.notifications_active_outlined),
      ('sound', '仅声音', Icons.volume_up_outlined),
      ('vibrate', '仅振动', Icons.vibration),
      ('silent', '静音通知', Icons.notifications_off_outlined),
    ];
    final duration = <String, String>{
      'workMinutes': '${cycle['workMinutes'] ?? 25}',
      'shortMinutes': '${cycle['shortMinutes'] ?? 5}',
      'longMinutes': '${cycle['longMinutes'] ?? 20}',
    };
    final form = GlobalKey<FormState>();
    final settings = await showModalBottomSheet<Map<String, dynamic>>(
      context: context,
      isScrollControlled: true,
      useSafeArea: true,
      showDragHandle: true,
      builder: (c) => StatefulBuilder(
        builder: (c, setSheetState) => Form(
          key: form,
          child: _settingsSheet(c, '番茄钟设置', [
            _settingsGroup([
              SwitchListTile(
                title: const Text('自动衔接专注与休息'),
                subtitle: const Text('开启后自动开始下一段，可随时暂停或结束。'),
                value: auto,
                onChanged: (value) => setSheetState(() => auto = value),
              ),
            ]),
            const SizedBox(height: 18),
            _settingsGroup([
              for (final field in [
                ('workMinutes', '专注', 1, 240),
                ('shortMinutes', '短休息', 1, 15),
                ('longMinutes', '长休息 · 第 4 轮后', 15, 30),
              ])
                TextFormField(
                  key: ValueKey(field.$1),
                  initialValue: duration[field.$1],
                  keyboardType: TextInputType.number,
                  inputFormatters: [FilteringTextInputFormatter.digitsOnly],
                  decoration: InputDecoration(
                    labelText: field.$2,
                    suffixText: '分钟',
                    filled: false,
                    contentPadding: const EdgeInsets.symmetric(
                      horizontal: 16,
                      vertical: 10,
                    ),
                    enabledBorder: InputBorder.none,
                    focusedBorder: UnderlineInputBorder(
                      borderSide: BorderSide(
                        color: Theme.of(c).colorScheme.primary,
                      ),
                    ),
                  ),
                  onChanged: (value) => duration[field.$1] = value,
                  validator: (raw) {
                    final value = int.tryParse(raw ?? '');
                    return value != null &&
                            value >= field.$3 &&
                            value <= field.$4
                        ? null
                        : '请输入 ${field.$3}–${field.$4} 分钟';
                  },
                ),
            ], title: '各段时长'),
            const SizedBox(height: 18),
            _settingsGroup([
              for (final (value, label, icon) in profiles)
                ListTile(
                  leading: Icon(icon, size: 20),
                  title: Text(label),
                  minTileHeight: 48,
                  selected: alert == value,
                  selectedTileColor: Theme.of(c).colorScheme.primaryContainer,
                  trailing: alert == value ? const Icon(Icons.check) : null,
                  onTap: () => setSheetState(() => alert = value),
                ),
            ], title: '到点提醒'),
            const SizedBox(height: 10),
            Text(
              '声音和振动遵循手机的通知、音量与勿扰设置。',
              style: Theme.of(c).textTheme.bodySmall,
            ),
            Align(
              alignment: AlignmentDirectional.centerStart,
              child: TextButton.icon(
                onPressed: () {
                  Navigator.pop(c);
                  action('permission', {
                    'type': data?['postGranted'] == true
                        ? 'timer_channel'
                        : 'post',
                  });
                },
                icon: const Icon(Icons.notifications_outlined, size: 18),
                label: Text(
                  data?['postGranted'] == true ? '打开系统提醒设置' : '允许发送通知',
                ),
              ),
            ),
            const SizedBox(height: 8),
            FilledButton(
              onPressed: () {
                if (form.currentState?.validate() != true) return;
                Navigator.pop(c, {
                  'auto': auto,
                  'alert': alert,
                  for (final field in duration.entries)
                    field.key: int.parse(field.value),
                });
              },
              child: const Text('保存设置'),
            ),
          ]),
        ),
      ),
    );
    if (settings != null) await action('focus_cycle_settings', settings);
  }

  Widget _heading(BuildContext c, String text, {Widget? trailing}) => Row(
    children: [
      Expanded(
        child: Text(
          text,
          style: Theme.of(c).textTheme.titleMedium
              ?.copyWith(fontWeight: FontWeight.w700),
        ),
      ),
      ?trailing,
    ],
  );
  Widget _card(BuildContext c, Widget child) => Material(
    color: Theme.of(c).colorScheme.surfaceContainerLow,
    shape: RoundedRectangleBorder(
      borderRadius: BorderRadius.circular(18),
      side: BorderSide(
        color: Theme.of(c).colorScheme.outlineVariant.withValues(alpha: .42),
      ),
    ),
    clipBehavior: Clip.antiAlias,
    child: Padding(
      padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 10),
      child: child,
    ),
  );
  void settings() {
    showModalBottomSheet<void>(
      context: context,
      isScrollControlled: true,
      useSafeArea: true,
      showDragHandle: true,
      builder: (c) {
        Widget numberRow(String key, String label, String subtitle) => ListTile(
          title: Text(label),
          subtitle: Text(subtitle),
          trailing: const Icon(Icons.chevron_right),
          onTap: () {
            Navigator.pop(c);
            editNumber(key, label);
          },
        );

        return _settingsSheet(c, '守护规则与权限', [
          _settingsGroup([
            ListTile(
              title: const Text('提醒强度'),
              subtitle: Text(levelLabel((rules['level'] as num? ?? 1).toInt())),
              trailing: const Icon(Icons.chevron_right),
              onTap: () {
                Navigator.pop(c);
                chooseLevel();
              },
            ),
            for (final (key, label) in const [
              ('cooldown', '提醒间隔（分钟）'),
              ('limit', '单次使用时长（分钟）'),
              ('switches', '五分钟切换次数'),
            ])
              numberRow(key, label, '${rules[key] ?? 0}'),
            ListTile(
              title: const Text('应用用途与误判反馈'),
              trailing: const Icon(Icons.chevron_right),
              onTap: () {
                Navigator.pop(c);
                apps();
              },
            ),
            ListTile(
              title: const Text('暂时减少提醒'),
              subtitle: const Text('30 分钟'),
              trailing: const Icon(Icons.chevron_right),
              onTap: () {
                action('attention_snooze', {'minutes': 30});
                Navigator.pop(c);
              },
            ),
          ], title: '提醒规则'),
          const SizedBox(height: 20),
          _settingsGroup([
            numberRow(
              'reviewHour',
              '每日回顾时间（小时）',
              '${rules['reviewHour'] ?? 0}',
            ),
            numberRow(
              'budget',
              '每日 AI 复盘次数（0–20）',
              '已使用 ${data?['spent'] ?? 0} / ${data?['budget'] ?? 0} 次 · 0 表示仅本地',
            ),
          ], title: '每日回顾'),
          const SizedBox(height: 20),
          _settingsGroup([
            for (final (type, label, granted) in const [
              ('usage', '使用情况访问', 'usageGranted'),
              ('listener', '通知读取', 'listenerGranted'),
              ('post', '发送通知', 'postGranted'),
              ('battery', '电池优化豁免', 'batteryExempt'),
              ('overlay', '悬浮窗', 'overlayGranted'),
              ('alarm', '精确计时提醒', 'alarmGranted'),
            ])
              ListTile(
                title: Text(label),
                subtitle: Text(data?[granted] == true ? '已授予' : '未授予或已撤销'),
                trailing: const Icon(Icons.open_in_new, size: 18),
                onTap: () {
                  Navigator.pop(c);
                  action('permission', {'type': type});
                },
              ),
            ListTile(
              title: const Text('ColorOS 后台运行指南'),
              trailing: const Icon(Icons.chevron_right),
              onTap: () {
                Navigator.pop(c);
                context.push('/home/permission_guide?brand=oppo');
              },
            ),
          ], title: '系统权限'),
        ]);
      },
    );
  }

  String levelLabel(int level) => const [
    '0 · 仅记录',
    '1 · 通知',
    '2 · 语音',
    '3 · 倒计时浮窗',
    '4 · 严格专注（10 秒冷静时间）',
  ][level.clamp(0, 4)];
  Future<void> chooseLevel() async {
    final selected = await showDialog<int>(
      context: context,
      builder: (c) => SimpleDialog(
        title: const Text('选择提醒强度'),
        contentPadding: const EdgeInsets.fromLTRB(16, 12, 16, 16),
        children: [
          _settingsGroup([
            for (var i = 0; i <= 4; i++)
              ListTile(
                title: Text(levelLabel(i)),
                selected: rules['level'] == i,
                trailing: rules['level'] == i ? const Icon(Icons.check) : null,
                onTap: () => Navigator.pop(c, i),
              ),
          ]),
        ],
      ),
    );
    if (selected == null || !mounted) return;
    if (selected == 4) {
      final confirmed = await showDialog<bool>(
        context: context,
        builder: (c) => AlertDialog(
          title: const Text('启用严格提醒？'),
          content: const Text('严格专注会显示带 10 秒冷静时间的浮窗，你随时可以调整。'),
          actions: [
            TextButton(
              onPressed: () => Navigator.pop(c, false),
              child: const Text('取消'),
            ),
            FilledButton(
              onPressed: () => Navigator.pop(c, true),
              child: const Text('启用'),
            ),
          ],
        ),
      );
      if (confirmed != true) return;
    }
    await action('attention_set_rule', {'level': selected});
  }

  Future<void> notificationDetail(Map<String, dynamic> n) async {
    final at = (n['at'] as num? ?? 0).toInt();
    await showDialog<void>(
      context: context,
      builder: (c) => AlertDialog(
        title: Text('${n['name']}'),
        content: SingleChildScrollView(
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text(
                at > 0
                    ? DateTime.fromMillisecondsSinceEpoch(at)
                          .toString()
                          .substring(0, 16)
                    : '',
              ),
              const SizedBox(height: 12),
              Text(
                '${n['title'] ?? ''}',
                style: Theme.of(c).textTheme.titleMedium,
              ),
              const SizedBox(height: 8),
              Text('${n['text'] ?? ''}'),
              const SizedBox(height: 12),
              const Text('仅在本机显示'),
            ],
          ),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(c),
            child: const Text('关闭'),
          ),
        ],
      ),
    );
  }

  Future<void> clearNotifications() async {
    final ok = await showDialog<bool>(
      context: context,
      builder: (c) => AlertDialog(
        title: const Text('清空通知历史？'),
        content: const Text('将删除本机保存的通知历史，无法撤销。'),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(c, false),
            child: const Text('取消'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(c, true),
            child: const Text('清空'),
          ),
        ],
      ),
    );
    if (ok == true) await action('notification_clear');
  }

  Future<void> customFocus() async {
    var title = '', minutes = '25';
    final result = await showDialog<(String, int)>(
      context: context,
      builder: (c) => AlertDialog(
        title: const Text('开始专注'),
        content: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            TextField(
              onChanged: (v) => title = v,
              decoration: const InputDecoration(labelText: '专注内容（可选）'),
            ),
            TextFormField(
              initialValue: minutes,
              onChanged: (v) => minutes = v,
              keyboardType: TextInputType.number,
              decoration: const InputDecoration(labelText: '时长（1 至 240 分钟）'),
            ),
          ],
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(c),
            child: const Text('取消'),
          ),
          FilledButton(
            onPressed: () {
              final n = int.tryParse(minutes);
              if (n != null && n > 0 && n <= 240) {
                Navigator.pop(c, (title.trim(), n));
              }
            },
            child: const Text('开始'),
          ),
        ],
      ),
    );
    if (result != null) {
      await action('focus_start', {
        'title': result.$1.isEmpty ? '专注' : result.$1,
        'minutes': result.$2,
        'kind': 'work',
      });
    }
  }

  Future<void> confirmNotification(Map<String, dynamic> notification) async {
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (c) => AlertDialog(
        title: const Text('转为待办？'),
        content: Text(
          '将创建“查看${notification['name']}通知（${notification['category'] ?? '其他'}）”，不会复制通知原文。',
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(c, false),
            child: const Text('取消'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(c, true),
            child: const Text('创建'),
          ),
        ],
      ),
    );
    if (confirmed == true) {
      await action('notification_todo', {'id': notification['id']});
    }
  }

  Future<void> editNumber(String key, String label) async {
    var input =
        '${key == 'budget' ? (data?['budget'] ?? 0) : (rules[key] ?? 0)}';
    final value = await showDialog<int>(
      context: context,
      builder: (c) => AlertDialog(
        title: Text(label),
        content: TextFormField(
          initialValue: input,
          onChanged: (v) => input = v,
          keyboardType: TextInputType.number,
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(c),
            child: const Text('取消'),
          ),
          FilledButton(
            onPressed: () {
              final n = int.tryParse(input);
              if (n != null && n >= 0 && (key != 'budget' || n <= 20)) {
                Navigator.pop(c, n);
              }
            },
            child: const Text('保存'),
          ),
        ],
      ),
    );
    if (value != null) {
      await action(key == 'budget' ? 'budget_set' : 'attention_set_rule', {
        key == 'budget' ? 'limit' : key: value,
      });
    }
  }

  void apps() {
    final purposes = rules['purposes'] as Map?;
    final usage = list('usage');
    showModalBottomSheet<void>(
      context: context,
      isScrollControlled: true,
      useSafeArea: true,
      showDragHandle: true,
      builder: (c) => _settingsSheet(c, '应用用途与误判反馈', [
        if (usage.isEmpty)
          const Text('暂无应用使用记录')
        else
          _settingsGroup([
            for (final raw in usage)
              ListTile(
                title: Text('${raw['name']}'),
                subtitle: Text(purposes?[raw['pkg']] as String? ?? '未设置用途'),
                trailing: const Icon(Icons.chevron_right),
                onTap: () {
                  Navigator.pop(c);
                  editApp(raw['pkg'] as String, '${raw['name']}');
                },
              ),
          ]),
      ]),
    );
  }

  Future<void> editApp(String pkg, String name) async {
    final purposes = Map<String, dynamic>.from(rules['purposes'] as Map? ?? {});
    final allow = List<String>.from(rules['allow'] as List? ?? []);
    final distract = List<String>.from(rules['distract'] as List? ?? []);
    var purpose = purposes[pkg] as String? ?? '';
    bool allowed = allow.contains(pkg), distracting = distract.contains(pkg);
    final ok = await showDialog<bool>(
      context: context,
      builder: (c) => StatefulBuilder(
        builder: (c, set) => AlertDialog(
          title: Text(name),
          content: SingleChildScrollView(
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                TextFormField(
                  initialValue: purpose,
                  onChanged: (v) => purpose = v,
                  decoration: const InputDecoration(labelText: '用途'),
                ),
                const SizedBox(height: 12),
                SwitchListTile(
                  contentPadding: EdgeInsets.zero,
                  title: const Text('允许使用（减少误判）'),
                  value: allowed,
                  onChanged: (v) => set(() {
                    allowed = v;
                    if (v) distracting = false;
                  }),
                ),
                const Divider(),
                SwitchListTile(
                  contentPadding: EdgeInsets.zero,
                  title: const Text('容易分心的应用'),
                  value: distracting,
                  onChanged: (v) => set(() {
                    distracting = v;
                    if (v) allowed = false;
                  }),
                ),
              ],
            ),
          ),
          actions: [
            TextButton(
              onPressed: () => Navigator.pop(c),
              child: const Text('取消'),
            ),
            FilledButton(
              onPressed: () => Navigator.pop(c, true),
              child: const Text('保存'),
            ),
          ],
        ),
      ),
    );
    if (ok == true) {
      purposes[pkg] = purpose.trim();
      allow.remove(pkg);
      distract.remove(pkg);
      if (allowed) allow.add(pkg);
      if (distracting) distract.add(pkg);
      await action('attention_set_rule', {
        'purposes': purposes,
        'allow': allow,
        'distract': distract,
      });
    }
  }

  void privacy() {
    final appsByPackage = <String, String>{};
    for (final raw in [...list('usage'), ...list('notifications')]) {
      final app = Map<String, dynamic>.from(raw as Map);
      final pkg = app['pkg'] as String?;
      if (pkg != null && pkg.isNotEmpty) {
        appsByPackage[pkg] = app['name'] as String? ?? pkg;
      }
    }
    final sharing = Map<String, dynamic>.from(data?['sharing'] as Map? ?? {});
    for (final pkg in sharing.keys) {
      appsByPackage.putIfAbsent(pkg, () => pkg);
    }
    const scopes = {'off': '不分享', 'category': '仅类别', 'redacted': '脱敏内容'};
    showModalBottomSheet<void>(
      context: context,
      isScrollControlled: true,
      useSafeArea: true,
      showDragHandle: true,
      builder: (c) => _settingsSheet(c, '通知隐私', [
        Text('默认不分享通知内容。可为每个应用单独设置。', style: Theme.of(c).textTheme.bodySmall),
        const SizedBox(height: 12),
        if (appsByPackage.isEmpty)
          const Text('暂无应用记录')
        else
          _settingsGroup([
            for (final entry in appsByPackage.entries)
              ListTile(
                title: Text(entry.value),
                subtitle: Text(entry.key),
                trailing: PopupMenuButton<String>(
                  initialValue: sharing[entry.key] as String? ?? 'off',
                  tooltip: '设置${entry.value}的分享范围',
                  onSelected: (scope) {
                    action('notification_share', {
                      'pkg': entry.key,
                      'scope': scope,
                    });
                    Navigator.pop(c);
                  },
                  itemBuilder: (_) => [
                    for (final scope in scopes.entries)
                      PopupMenuItem(value: scope.key, child: Text(scope.value)),
                  ],
                  child: Row(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      Text(scopes[sharing[entry.key]] ?? scopes['off']!),
                      const Icon(Icons.arrow_drop_down, size: 20),
                    ],
                  ),
                ),
              ),
          ]),
      ]),
    );
  }
}

class _FocusDial extends CustomPainter {
  const _FocusDial(this.ratio, this.accent);
  final double ratio;
  final Color accent;
  @override
  void paint(Canvas canvas, Size size) {
    final center = size.center(Offset.zero);
    final radius = math.max(0.0, size.shortestSide / 2 - 5);
    final circle = Rect.fromCircle(center: center, radius: radius);
    final ring = Paint()
      ..style = PaintingStyle.stroke
      ..strokeCap = StrokeCap.round
      ..strokeWidth = 5;
    canvas.drawCircle(
      center,
      radius,
      ring..color = accent.withValues(alpha: .16),
    );
    if (ratio > 0) {
      canvas.drawArc(
        circle,
        -math.pi / 2,
        ratio * math.pi * 2,
        false,
        ring..color = accent,
      );
    }
    for (var step = 0; step < 4; step++) {
      final angle = step * math.pi / 2;
      final tick =
          center + Offset(math.cos(angle), math.sin(angle)) * (radius - 9);
      canvas.drawCircle(
        tick,
        1.8,
        Paint()..color = accent.withValues(alpha: .55),
      );
    }
  }

  @override
  bool shouldRepaint(_FocusDial old) =>
      old.ratio != ratio || old.accent != accent;
}
