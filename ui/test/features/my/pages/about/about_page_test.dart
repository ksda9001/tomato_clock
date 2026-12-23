import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:go_router/go_router.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:ui/core/router/go_router_manager.dart';
import 'package:ui/features/my/pages/about/about_page.dart';
import 'package:ui/features/my/pages/feedback/feedback_page.dart';
import 'package:ui/features/my/router_config.dart';
import 'package:ui/l10n/generated/app_localizations.dart';
import 'package:ui/services/storage_service.dart';
import 'package:ui/theme/app_icon_controller.dart';
import 'package:ui/theme/app_icon_variant.dart';
import 'package:ui/widgets/agent_avatar.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  const deviceChannel = MethodChannel('device_info');
  const accountChannel = MethodChannel('cn.com.omnimind.bot/account');

  setUp(() async {
    SharedPreferences.setMockInitialValues(<String, Object>{});
    await StorageService.init();
    AppIconController.syncFromStorage();
  });

  testWidgets('About and the default Agent avatar follow the same app icon', (
    tester,
  ) async {
    const appStateChannel = MethodChannel('cn.com.omnimind.bot/app_state');
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    messenger.setMockMethodCallHandler(appStateChannel, (_) async {
      throw MissingPluginException();
    });
    addTearDown(() => messenger.setMockMethodCallHandler(appStateChannel, null));
    final controller = AppIconController();
    addTearDown(controller.dispose);
    const tint = Color(0xFFDBB9C7);
    const avatarKey = ValueKey('default-agent-avatar');
    await tester.pumpWidget(
      const MaterialApp(
        home: Column(
          children: [
            AgentAvatarCircle(key: avatarKey, backgroundColor: tint),
            Expanded(child: AboutPage()),
          ],
        ),
      ),
    );
    await tester.pumpAndSettle();

    final sparkle = find.image(AssetImage(AppIconVariant.sparkle.assetPath));
    expect(sparkle, findsNWidgets(2));

    expect(await controller.setVariant(AppIconVariant.classic), isTrue);
    await tester.pumpAndSettle();

    final classic = find.image(AssetImage(AppIconVariant.classic.assetPath));
    expect(sparkle, findsNothing);
    expect(classic, findsNWidgets(2));
    final avatar = tester.widget<Image>(
      find.descendant(of: find.byKey(avatarKey), matching: classic),
    );
    expect(avatar.color, tint);
    expect(avatar.colorBlendMode, BlendMode.modulate);
    expect(tester.takeException(), isNull);
  });

  tearDown(() async {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(deviceChannel, null);
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(accountChannel, null);
  });

  testWidgets('renders version without update section', (tester) async {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(deviceChannel, (call) async {
          if (call.method == 'getAppVersion') {
            return <String, dynamic>{'versionName': '0.0.1'};
          }
          return null;
        });

    await tester.pumpWidget(
      const MaterialApp(
        locale: Locale('zh'),
        localizationsDelegates: AppLocalizations.localizationsDelegates,
        supportedLocales: AppLocalizations.supportedLocales,
        home: AboutPage(),
      ),
    );
    await tester.pumpAndSettle();

    expect(find.byType(SingleChildScrollView), findsOneWidget);
    expect(find.text('Version 0.0.1'), findsOneWidget);
    expect(find.text('Omnibot'), findsNothing);
    expect(find.text('检查更新'), findsNothing);
    expect(find.text('查看新版本'), findsNothing);
    expect(find.text('加入 beta 测试'), findsNothing);
    expect(find.text('安装包下载源'), findsNothing);
    expect(find.text('小万官网'), findsNothing);
    expect(find.text('请求日志'), findsOneWidget);
    expect(find.text('运行日志'), findsOneWidget);
    expect(find.text('使用手册'), findsOneWidget);
    expect(find.text('我要反馈'), findsOneWidget);
  });

  testWidgets('opens the in-app feedback form', (tester) async {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(deviceChannel, (call) async {
          if (call.method == 'getAppVersion') {
            return <String, dynamic>{'versionName': '0.0.1'};
          }
          return null;
        });

    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(accountChannel, (call) async => '');
    final router = GoRouter(
      navigatorKey: GoRouterManager.rootNavigatorKey,
      initialLocation: '/my/about',
      routes: myRoutes
          .where(
            (route) =>
                route.path == '/my/about' || route.path == '/my/feedback',
          )
          .toList(),
    );
    addTearDown(router.dispose);

    await tester.pumpWidget(
      MaterialApp.router(
        routerConfig: router,
        locale: const Locale('zh'),
        localizationsDelegates: AppLocalizations.localizationsDelegates,
        supportedLocales: AppLocalizations.supportedLocales,
      ),
    );
    await tester.pumpAndSettle();

    expect(find.text('Version 0.0.1'), findsOneWidget);
    expect(find.text('已是最新版'), findsNothing);
    expect(find.text('检查更新'), findsNothing);
    expect(find.text('请求日志'), findsOneWidget);
    expect(find.text('使用手册'), findsOneWidget);
    expect(find.text('我要反馈'), findsOneWidget);

    final feedbackButton = find.text('我要反馈');
    await tester.ensureVisible(feedbackButton);
    await tester.tap(feedbackButton);
    await tester.pumpAndSettle();
    expect(router.state.uri.path, '/my/feedback');
    expect(find.byType(FeedbackPage), findsOneWidget);
    expect(find.byKey(const ValueKey('feedback-title')), findsOneWidget);
    expect(router.canPop(), isTrue);

    router.pop();
    await tester.pumpAndSettle();
    expect(router.state.uri.path, '/my/about');
    expect(find.byType(AboutPage), findsOneWidget);
  });
}
