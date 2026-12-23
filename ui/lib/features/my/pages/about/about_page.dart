import 'package:flutter/material.dart';
import 'package:lucide_icons_flutter/lucide_icons.dart';
import 'package:ui/widgets/omni_adaptive_layout.dart';
import 'package:ui/core/router/go_router_manager.dart';
import 'package:ui/l10n/l10n.dart';
import 'package:ui/services/device_service.dart';
import 'package:ui/theme/app_icon_controller.dart';
import 'package:ui/theme/theme_context.dart';
import 'package:ui/utils/ui.dart';
import 'package:ui/widgets/common_app_bar.dart';
import 'package:ui/widgets/settings_ui.dart';

class AboutPage extends StatefulWidget {
  const AboutPage({super.key});

  @override
  State<AboutPage> createState() => _AboutPageState();
}

class _AboutPageState extends State<AboutPage> {
  static const String _zhUserGuideUrl =
      'https://omnimind-ai.github.io/OmniBot-Docs';
  static const String _enUserGuideUrl =
      'https://omnimind-ai.github.io/OmniBot-Docs/en/';

  String _version = '';

  @override
  void initState() {
    super.initState();
    _loadVersion();
  }

  Future<void> _loadVersion() async {
    try {
      final versionInfo = await DeviceService.getAppVersion();
      if (!mounted) return;
      if (versionInfo != null) {
        final versionName = versionInfo['versionName'] as String?;
        setState(() {
          _version = 'Version ${versionName ?? '-'}';
        });
        return;
      }
      setState(() {
        _version = 'Version -';
      });
    } catch (e) {
      debugPrint('加载版本号失败: $e');
      if (!mounted) return;
      setState(() {
        _version = 'Version -';
      });
    }
  }

  void _openUserGuide() {
    final isEnglish = Localizations.localeOf(context).languageCode != 'zh';
    GoRouterManager.push(
      '/webview/webview_page',
      extra: <String, dynamic>{
        'url': isEnglish ? _enUserGuideUrl : _zhUserGuideUrl,
        'title': context.trLegacy('使用手册'),
        'appBarBackClosesPage': true,
      },
    );
  }

  void _openFeedback() => GoRouterManager.push('/my/feedback');

  Widget _buildHero(bool compact) {
    final palette = context.omniPalette;
    return Column(
      children: [
        SizedBox(
          width: compact ? 72 : 88,
          height: compact ? 72 : 88,
          child: ValueListenableBuilder(
            valueListenable: AppIconController.currentNotifier,
            builder: (context, variant, _) => Image.asset(
              variant.assetPath,
              fit: BoxFit.contain,
              gaplessPlayback: true,
              errorBuilder: (context, error, stackTrace) {
                return Icon(
                  LucideIcons.bot,
                  size: 56,
                  color: palette.accentPrimary,
                );
              },
            ),
          ),
        ),
        SizedBox(height: compact ? 8 : 12),
        Text(
          context.l10n.brandName,
          textAlign: TextAlign.center,
          style: TextStyle(
            fontSize: compact ? 21 : 24,
            fontWeight: FontWeight.w600,
            letterSpacing: 0.2,
            color: palette.textPrimary,
          ),
        ),
        const SizedBox(height: 6),
        Container(
          padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 3.5),
          decoration: BoxDecoration(
            color: palette.surfaceSecondary,
            borderRadius: BorderRadius.circular(999),
            border: Border.all(
              color: palette.borderSubtle.withValues(alpha: 0.7),
              width: 0.65,
            ),
          ),
          child: Text(
            _version,
            textAlign: TextAlign.center,
            style: TextStyle(
              fontSize: 12,
              fontWeight: FontWeight.w500,
              color: palette.textSecondary,
              letterSpacing: 0.2,
            ),
          ),
        ),
        SizedBox(height: compact ? 10 : 12),
        ConstrainedBox(
          constraints: BoxConstraints(maxWidth: compact ? 300 : 320),
          child: Text(
            context.l10n.aboutDescription,
            textAlign: TextAlign.center,
            style: TextStyle(
              fontSize: 12.5,
              fontWeight: FontWeight.w400,
              height: 1.5,
              color: palette.textSecondary,
            ),
          ),
        ),
      ],
    );
  }

  Widget _buildGroups(bool compact) {
    final isEnglish = Localizations.localeOf(context).languageCode != 'zh';

    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        OmniSettingsGroup(
          title: isEnglish ? 'Help & Feedback' : '帮助与反馈',
          children: [
            OmniSettingsTile(
              icon: LucideIcons.bookOpen,
              title: context.trLegacy('使用手册'),
              onTap: _openUserGuide,
            ),
            OmniSettingsTile(
              icon: LucideIcons.messageSquare,
              title: context.trLegacy('我要反馈'),
              onTap: _openFeedback,
            ),
          ],
        ),
        const SizedBox(height: 20),
        OmniSettingsGroup(
          title: isEnglish ? 'Diagnostics & Logs' : '诊断与日志',
          children: [
            OmniSettingsTile(
              icon: LucideIcons.receiptText,
              title: context.trLegacy('请求日志'),
              onTap: () {
                GoRouterManager.push('/my/about/request-logs');
              },
            ),
            OmniSettingsTile(
              icon: LucideIcons.bug,
              title: context.trLegacy('运行日志'),
              onTap: () {
                GoRouterManager.push('/my/about/runtime-logs');
              },
            ),
          ],
        ),
      ],
    );
  }

  @override
  Widget build(BuildContext context) {
    final palette = context.omniPalette;

    return Scaffold(
      extendBodyBehindAppBar: true,
      backgroundColor: palette.pageBackground,
      appBar: CommonAppBar(
        title: context.l10n.settingsAboutTitle,
        primary: true,
        frostedBackdrop: true,
      ),
      body: OmniContentWidth(
        child: SafeArea(
          top: false,
          bottom: false,
          child: LayoutBuilder(
            builder: (bodyContext, constraints) {
              final compact = constraints.maxHeight < 760;
              return Center(
                child: ConstrainedBox(
                  constraints: const BoxConstraints(maxWidth: 520),
                  child: SingleChildScrollView(
                    padding: edgeToEdgeScrollPadding(
                      bodyContext,
                      EdgeInsets.fromLTRB(
                        16,
                        compact ? 8 : 16,
                        16,
                        compact ? 20 : 32,
                      ),
                      includeTop: true,
                    ),
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.stretch,
                      children: [
                        SizedBox(height: compact ? 4 : 8),
                        _buildHero(compact),
                        SizedBox(height: compact ? 18 : 24),
                        _buildGroups(compact),
                      ],
                    ),
                  ),
                ),
              );
            },
          ),
        ),
      ),
    );
  }
}
