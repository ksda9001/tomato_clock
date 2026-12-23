import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:go_router/go_router.dart';
import 'package:ui/features/home/pages/attention_page.dart';
import 'package:ui/theme/app_theme.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel('omni/attention');
  final calls = <MethodCall>[];
  setUp(() {
    calls.clear();
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, (call) async {
          calls.add(call);
          return jsonEncode({
            'mode': 'normal',
            'focus': {'status': 'idle'},
            'todos': [],
            'rules': {'level': 1},
            'week': [],
            'usageGranted': true,
            'monitor': true,
            'serviceRunning': false,
            'foreground': '浏览器',
            'switches': 3,
            'usage': [
              {'pkg': 'sample.app', 'name': '浏览器', 'ms': 180000, 'opens': 4},
            ],
            'notifications': [
              {
                'id': 'n1',
                'pkg': 'notify.app',
                'name': '提醒',
                'category': '事项',
                'title': '本机标题',
                'text': '本机正文',
                'at': 1700000000000,
              },
            ],
            'sharing': {'shared.app': 'category'},
          });
        });
  });
  tearDown(
    () => TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, null),
  );
  testWidgets('loads local snapshot and starts focus', (tester) async {
    await tester.pumpWidget(
      const MaterialApp(home: Scaffold(body: AttentionPage())),
    );
    await tester.pump();
    expect(find.text('DeepThink'), findsOneWidget);
    await tester.tap(find.text('开始专注'));
    await tester.pump();
    final start = calls.lastWhere((c) => c.method == 'focus_start');
    expect(jsonDecode(start.arguments as String)['minutes'], 25);
    await tester.pumpWidget(const SizedBox());
  });
  testWidgets('a one-minute custom timer sends the entered title', (
    tester,
  ) async {
    await tester.pumpWidget(const MaterialApp(home: AttentionPage()));
    await tester.pump();
    await tester.tap(find.text('自定义'));
    await tester.pumpAndSettle();
    await tester.enterText(find.byType(TextField).first, '校对');
    await tester.enterText(find.byType(TextField).last, '1');
    await tester.tap(find.text('开始'));
    await tester.pumpAndSettle();
    final args = jsonDecode(
      calls.lastWhere((c) => c.method == 'focus_start').arguments as String,
    );
    expect(args['minutes'], 1);
    expect(args['title'], '校对');
    await tester.pumpWidget(const SizedBox());
  });
  testWidgets('four completed rounds queue a long break', (tester) async {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, (call) async {
          calls.add(call);
          return jsonEncode({
            'mode': 'normal',
            'focus': {'status': 'idle'},
            'pomodoro': {
              'completed': 4,
              'nextKind': 'long_break',
              'nextMinutes': 20,
            },
          });
        });
    await tester.pumpWidget(const MaterialApp(home: AttentionPage()));
    await tester.pumpAndSettle();
    expect(find.text('20:00'), findsOneWidget);
    expect(find.text('本组 4 / 4'), findsOneWidget);
    await tester.tap(find.text('开始长休息'));
    await tester.pump();
    expect(calls.last.method, 'focus_next');
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('saves auto timing, long break duration, and vibration', (
    tester,
  ) async {
    tester.view.physicalSize = const Size(390, 840);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    await tester.pumpWidget(
      MaterialApp(theme: AppTheme.lightTheme, home: const AttentionPage()),
    );
    await tester.pumpAndSettle();
    await tester.tap(find.byTooltip('番茄钟设置'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('自动衔接专注与休息'));
    await tester.enterText(find.byKey(const ValueKey('longMinutes')), '30');
    await tester.ensureVisible(find.text('仅振动'));
    await tester.tap(find.text('仅振动'));
    await tester.pumpAndSettle();
    expect(
      tester.widget<ListTile>(find.widgetWithText(ListTile, '仅振动')).selected,
      isTrue,
    );
    await tester.ensureVisible(find.text('保存设置'));
    final save = tester.element(find.text('保存设置'));
    expect(Theme.of(save).colorScheme.primary, const Color(0xff12624f));
    await tester.tap(find.text('保存设置'));
    await tester.pumpAndSettle();
    final settings = calls.lastWhere((c) => c.method == 'focus_cycle_settings');
    expect(jsonDecode(settings.arguments as String), {
      'auto': true,
      'alert': 'vibrate',
      'workMinutes': 25,
      'shortMinutes': 5,
      'longMinutes': 30,
    });
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('manual plan is selected explicitly', (tester) async {
    await tester.pumpWidget(
      const MaterialApp(home: Scaffold(body: AttentionPage())),
    );
    await tester.pump();
    await tester.scrollUntilVisible(
      find.text('自动计划'),
      160,
      scrollable: find.byType(Scrollable).first,
    );
    await tester.pumpAndSettle();
    await tester.tap(find.text('自动计划').first);
    await tester.pumpAndSettle();
    await tester.tap(find.text('手动计划').last);
    await tester.pumpAndSettle();
    expect(
      jsonDecode(
        calls.lastWhere((c) => c.method == 'plan_set_mode').arguments as String,
      )['mode'],
      'manual',
    );
    await tester.pumpWidget(const SizedBox());
  });
  testWidgets('sections switch without polling in the background', (
    tester,
  ) async {
    await tester.pumpWidget(
      const MaterialApp(home: Scaffold(body: AttentionPage())),
    );
    await tester.pump();
    expect(find.text('任务'), findsOneWidget);
    await tester.tap(find.text('任务'));
    await tester.pump();
    expect(find.text('待办'), findsOneWidget);
    expect(find.text('专注时刻'), findsNothing);
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.paused);
    final before = calls.where((c) => c.method == 'snapshot').length;
    await tester.pump(const Duration(seconds: 11));
    expect(calls.where((c) => c.method == 'snapshot').length, before);
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
    await tester.pump();
    expect(
      calls.where((c) => c.method == 'snapshot').length,
      greaterThan(before),
    );
    await tester.pumpWidget(const SizedBox());
  });
  testWidgets('usage and notification detail', (tester) async {
    await tester.pumpWidget(
      const MaterialApp(home: Scaffold(body: AttentionPage())),
    );
    await tester.pump();
    await tester.tap(find.text('洞察'));
    await tester.pump();
    await tester.ensureVisible(find.text('今日应用使用'));
    await tester.pumpAndSettle();
    expect(find.text('当前应用：浏览器 · 近 5 分钟切换 3 次'), findsOneWidget);
    expect(find.text('使用 3 分钟 · 打开 4 次'), findsOneWidget);
    await tester.ensureVisible(find.text('提醒 · 事项'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('提醒 · 事项'));
    await tester.pumpAndSettle();
    expect(find.text('本机标题'), findsOneWidget);
    expect(find.text('本机正文'), findsOneWidget);
    await tester.tap(find.text('关闭'));
    await tester.pumpAndSettle();
    await tester.ensureVisible(find.text('清空历史'));
    await tester.tap(find.text('清空历史'));
    await tester.pumpAndSettle();
    expect(calls.where((c) => c.method == 'notification_clear'), isEmpty);
    await tester.tap(find.text('清空'));
    await tester.pumpAndSettle();
    expect(calls.where((c) => c.method == 'notification_clear'), hasLength(1));
    await tester.pumpWidget(const SizedBox());
  });
  testWidgets('indefinite vacation is manual', (tester) async {
    await tester.pumpWidget(
      const MaterialApp(home: Scaffold(body: AttentionPage())),
    );
    await tester.pump();
    await tester.scrollUntilVisible(
      find.text('休假'),
      180,
      scrollable: find.byType(Scrollable).first,
    );
    await tester.pumpAndSettle();
    await tester.tap(find.text('休假'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('无限期'));
    await tester.pumpAndSettle();
    expect(
      tester.widget<SwitchListTile>(find.byType(SwitchListTile).last).value,
      false,
    );
    await tester.tap(find.text('确认'));
    await tester.pumpAndSettle();
    final args = jsonDecode(
      calls.lastWhere((c) => c.method == 'vacation_start').arguments as String,
    );
    expect(args['until'], 0);
    expect(args['autoResume'], false);
    await tester.pumpWidget(const SizedBox());
  });
  testWidgets('break starts five minutes', (tester) async {
    await tester.pumpWidget(
      const MaterialApp(home: Scaffold(body: AttentionPage())),
    );
    await tester.pump();
    await tester.tap(find.text('休息 5 分钟'));
    await tester.pump();
    final args = jsonDecode(
      calls.lastWhere((c) => c.method == 'focus_start').arguments as String,
    );
    expect(args['minutes'], 5);
    expect(args['kind'], 'break');
    await tester.pumpWidget(const SizedBox());
  });
  testWidgets('proposal requires explicit choice with its identity', (
    tester,
  ) async {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, (call) async {
          calls.add(call);
          return jsonEncode({
            'mode': 'manual',
            'focus': {'status': 'idle'},
            'todos': [],
            'rules': {'level': 1},
            'week': [],
            'proposal': {'id': 'p1', 'message': '安排一次专注'},
          });
        });
    await tester.pumpWidget(
      const MaterialApp(home: Scaffold(body: AttentionPage())),
    );
    await tester.pump();
    expect(find.text('安排一次专注'), findsOneWidget);
    expect(find.text('建议有效期为 10 分钟'), findsOneWidget);
    await tester.tap(find.text('确认执行'));
    await tester.pump();
    expect(
      jsonDecode(
        calls.lastWhere((c) => c.method == 'proposal_accept').arguments
            as String,
      )['id'],
      'p1',
    );
    await tester.pumpWidget(const SizedBox());
  });
  testWidgets(
    'companion card renders latest message and triggers check-in and open',
    (tester) async {
      String? pushedRoute;
      final router = GoRouter(
        routes: [
          GoRoute(
            path: '/',
            builder: (_, _) => const Scaffold(body: AttentionPage()),
          ),
          GoRoute(
            path: '/home/chat',
            builder: (_, state) {
              pushedRoute = state.uri.toString();
              return const Scaffold(body: Text('chat-dest'));
            },
          ),
        ],
      );
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockMethodCallHandler(channel, (call) async {
            calls.add(call);
            return jsonEncode({
              'mode': 'normal',
              'focus': {'status': 'idle'},
              'todos': [],
              'rules': {'level': 1},
              'week': [],
              if (call.method == 'companion_open') 'companionRoute': '/home/chat?conversationId=42&mode=agent&agentId=deepthink-acp',
              'companion': {
                'enabled': true,
                'modelReady': true,
                'conversationId': 42,
                'dailyCap': 12,
                'dailyUsed': 2,
                'cooldownMinutes': 30,
                'morningHour': 9,
                'middayHour': 14,
                'eveningHour': 21,
                'onDistraction': true,
                'onFocusComplete': true,
                'onUrgentNotice': true,
                'lastAt': 1700000000000,
                'lastTrigger': '晨间签到',
                'lastText': '早上好，今天先推进最重要的那一件事。',
                'lastError': '',
                'running': false,
                'pendingRoute': '',
              },
            });
          });
      tester.view.physicalSize = const Size(390, 1200);
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.resetPhysicalSize);
      addTearDown(tester.view.resetDevicePixelRatio);
      await tester.pumpWidget(MaterialApp.router(routerConfig: router));
      await tester.pump();
      expect(find.text('DeepThink 陪伴'), findsOneWidget);
      expect(find.text('早上好，今天先推进最重要的那一件事。'), findsOneWidget);
      await tester.ensureVisible(find.text('聊聊现在'));
      await tester.tap(find.text('聊聊现在'));
      await tester.pump();
      expect(calls.where((c) => c.method == 'companion_checkin'), hasLength(1));
      await tester.ensureVisible(find.text('继续对话'));
      await tester.tap(find.text('继续对话'));
      await tester.pumpAndSettle();
      expect(calls.where((c) => c.method == 'companion_open'), hasLength(1));
      expect(
        pushedRoute,
        '/home/chat?conversationId=42&mode=agent&agentId=deepthink-acp',
      );
      expect(find.text('chat-dest'), findsOneWidget);
      await tester.pumpWidget(const SizedBox());
    },
  );
  testWidgets('agent tab updates Dot companion toggle and daily cap', (
    tester,
  ) async {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, (call) async {
          calls.add(call);
          return jsonEncode({
            'mode': 'normal',
            'focus': {'status': 'idle'},
            'todos': [],
            'rules': {'level': 1},
            'week': [],
            'companion': {
              'enabled': true,
              'modelReady': true,
              'conversationId': 42,
              'dailyCap': 12,
              'dailyUsed': 1,
              'cooldownMinutes': 30,
              'morningHour': 9,
              'middayHour': 14,
              'eveningHour': 21,
              'onDistraction': true,
              'onFocusComplete': true,
              'onUrgentNotice': true,
              'reasoningEffort': 'default',
              'lastAt': 0,
              'lastTrigger': '',
              'lastText': '',
              'lastError': '',
              'running': false,
              'pendingRoute': '',
            },
          });
        });
    tester.view.physicalSize = const Size(390, 1200);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    await tester.pumpWidget(
      const MaterialApp(home: Scaffold(body: AttentionPage())),
    );
    await tester.pump();
    await tester.tap(find.text('Agent'));
    await tester.pump();
    expect(find.text('DeepThink 主动陪伴'), findsOneWidget);
    expect(find.text('今日已主动发言 1 / 12 次'), findsOneWidget);
    await tester.ensureVisible(find.text('20'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('20'));
    await tester.pump();
    final capCall = calls.lastWhere((c) => c.method == 'companion_config');
    expect(jsonDecode(capCall.arguments as String)['dailyCap'], 20);
    await tester.ensureVisible(find.widgetWithText(ChoiceChip, '高'));
    await tester.pumpAndSettle();
    await tester.tap(find.widgetWithText(ChoiceChip, '高'));
    await tester.pump();
    final effortCall = calls.lastWhere((c) => c.method == 'companion_config');
    expect(
      jsonDecode(effortCall.arguments as String)['reasoningEffort'],
      'high',
    );
    await tester.ensureVisible(find.text('开启 AI 主动陪伴'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('开启 AI 主动陪伴'));
    await tester.pump();
    final toggleCall = calls.lastWhere((c) => c.method == 'companion_config');
    expect(jsonDecode(toggleCall.arguments as String)['enabled'], false);
    await tester.pumpWidget(const SizedBox());
  });
}
