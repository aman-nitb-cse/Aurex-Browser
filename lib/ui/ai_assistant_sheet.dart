import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:uuid/uuid.dart';
import '../core/browser_controller.dart';
import '../core/browser_models.dart';
import '../core/page_ai_engine.dart';
import 'glass_theme.dart';

/// Aurex AI Page Assistant:
/// - Instant 0ms Offline TL;DR & Keyword Extraction (zero API key required)
/// - Interactive Page Q&A Chat (Offline or BYOK Gemini / Claude / OpenAI / Local Ollama)
/// - 1-tap Save Summary to Page Notes
Future<void> showAiAssistantSheet(
  BuildContext context,
  BrowserController controller, {
  required void Function(String msg) onToast,
}) async {
  if (controller.activeTab.isStartPage) {
    onToast('Open a webpage first to summarize or chat with Aurex AI');
    return;
  }

  var seg = 0; // 0 = TL;DR, 1 = Ask Page, 2 = AI Setup
  var loadingPage = true;
  var fetchedOnce = false;
  ReaderArticle? article;
  OfflinePageSummary? summary;

  final messages = <AiChatMessage>[];
  var thinking = false;
  final promptCtrl = TextEditingController();

  // Local AI config editors
  var selProvider = controller.aiProvider;
  final keyCtrl = TextEditingController(text: controller.aiApiKey);
  final modelCtrl = TextEditingController(text: controller.aiModelName);
  final endpointCtrl = TextEditingController(text: controller.aiCustomEndpoint);

  Future<void> sendPrompt(String raw, StateSetter setSheetState) async {
    final q = raw.trim();
    final art = article;
    if (q.isEmpty || art == null || thinking) return;
    promptCtrl.clear();
    final now = DateTime.now().millisecondsSinceEpoch;
    setSheetState(() {
      messages.add(AiChatMessage(isUser: true, text: q, timestampMs: now));
      thinking = true;
    });
    final reply = await PageAiEngine.askProvider(
      provider: controller.aiProvider,
      apiKey: controller.aiApiKey,
      modelName: controller.aiModelName,
      customEndpoint: controller.aiCustomEndpoint,
      article: art,
      userPrompt: q,
    );
    setSheetState(() {
      messages.add(AiChatMessage(
        isUser: false,
        text: reply,
        timestampMs: DateTime.now().millisecondsSinceEpoch,
      ));
      thinking = false;
    });
  }

  try {
    await showModalBottomSheet<void>(
      context: context,
      isScrollControlled: true,
      useSafeArea: true,
      backgroundColor: Colors.transparent,
      builder: (ctx) => StatefulBuilder(
        builder: (ctx, setSheetState) {
          if (!fetchedOnce) {
            fetchedOnce = true;
            controller.extractReaderArticleActive().then((art) {
              if (!ctx.mounted) return;
              final resolved = art ??
                  ReaderArticle(
                    title: controller.activeTab.title,
                    siteName: controller.activeTab.host,
                    url: controller.activeTab.url,
                    blocks: const [],
                  );
              setSheetState(() {
                article = resolved;
                summary = PageAiEngine.summarizeOffline(resolved);
                loadingPage = false;
              });
            });
          }

          final p = AurexPalette.of(ctx);
          final mq = MediaQuery.of(ctx);
          final availH = (mq.size.height - mq.padding.top - mq.viewInsets.bottom - 20)
              .clamp(300.0, mq.size.height * 0.88);

          return Padding(
            padding: EdgeInsets.only(left: 12, right: 12, top: 8, bottom: mq.viewInsets.bottom + 12),
            child: ConstrainedBox(
              constraints: BoxConstraints(maxHeight: availH),
              child: GlassCard(
                radius: AurexRadii.window,
                optical: true,
                opacityOverride: p.dark ? 0.93 : 0.97,
                padding: const EdgeInsets.fromLTRB(16, 12, 16, 14),
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Center(
                      child: Container(
                        width: 38,
                        height: 4.5,
                        margin: const EdgeInsets.only(bottom: 11),
                        decoration: BoxDecoration(
                          borderRadius: BorderRadius.circular(999),
                          color: p.textTertiary.withValues(alpha: 0.4),
                        ),
                      ),
                    ),
                    Row(
                      children: [
                        SquircleIcon(icon: Icons.auto_awesome_rounded, color: p.purple, size: 34),
                        const SizedBox(width: 10),
                        Expanded(
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Text('Aurex AI', style: TextStyle(color: p.textPrimary, fontSize: 16.5, fontWeight: FontWeight.w800)),
                              Text(
                                '${controller.aiProvider.label} · ${controller.activeTab.host}',
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                                style: TextStyle(color: p.textSecondary, fontSize: 11.5),
                              ),
                            ],
                          ),
                        ),
                        if (seg == 0 && summary != null)
                          IconButton(
                            icon: Icon(Icons.sticky_note_2_outlined, color: p.warn, size: 20),
                            tooltip: 'Save TL;DR to Page Notes',
                            onPressed: () async {
                              final sum = summary!;
                              final now = DateTime.now().millisecondsSinceEpoch;
                              await controller.upsertPageNote(PageNote(
                                id: const Uuid().v4(),
                                url: controller.cleanUrlForPrivacy(controller.activeTab.url),
                                host: controller.activeTab.host,
                                title: 'AI Summary · ${controller.activeTab.title}',
                                content: sum.bullets.map((b) => '• $b').join('\n\n'),
                                createdAtMs: now,
                                updatedAtMs: now,
                              ));
                              onToast('Summary saved to Page Notes ✓');
                            },
                          ),
                      ],
                    ),
                    const SizedBox(height: 10),
                    GlassSegmented(
                      options: const ['TL;DR', 'Ask Page', 'AI Setup'],
                      selectedIndex: seg,
                      onSelected: (i) => setSheetState(() => seg = i),
                    ),
                    const SizedBox(height: 10),

                    if (loadingPage && seg != 2)
                      Padding(
                        padding: const EdgeInsets.symmetric(vertical: 34),
                        child: CircularProgressIndicator(color: p.purple),
                      )
                    else if (seg == 0)
                      Flexible(
                        child: SingleChildScrollView(
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              if ((summary?.keywords ?? const []).isNotEmpty) ...[
                                Text('KEY TOPICS', style: TextStyle(color: p.textSecondary, fontSize: 10.8, fontWeight: FontWeight.w700, letterSpacing: 0.5)),
                                const SizedBox(height: 6),
                                Wrap(
                                  spacing: 6,
                                  runSpacing: 6,
                                  children: summary!.keywords.map((kw) {
                                    return Container(
                                      padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 5),
                                      decoration: BoxDecoration(
                                        borderRadius: BorderRadius.circular(999),
                                        color: p.purple.withValues(alpha: p.dark ? 0.22 : 0.12),
                                        border: Border.all(color: p.purple.withValues(alpha: 0.35)),
                                      ),
                                      child: Text('#$kw', style: TextStyle(color: p.textPrimary, fontSize: 11.5, fontWeight: FontWeight.w600)),
                                    );
                                  }).toList(),
                                ),
                                const SizedBox(height: 12),
                              ],
                              Row(
                                children: [
                                  Text(
                                    'INSTANT TAKEAWAYS (${summary?.readMinutes ?? 1} MIN READ)',
                                    style: TextStyle(color: p.textSecondary, fontSize: 10.8, fontWeight: FontWeight.w700, letterSpacing: 0.5),
                                  ),
                                  const Spacer(),
                                  GestureDetector(
                                    onTap: () {
                                      final txt = (summary?.bullets ?? const []).map((b) => '• $b').join('\n\n');
                                      Clipboard.setData(ClipboardData(text: txt));
                                      onToast('Summary copied ✓');
                                    },
                                    child: Text('Copy', style: TextStyle(color: p.accent, fontSize: 12, fontWeight: FontWeight.w700)),
                                  ),
                                ],
                              ),
                              const SizedBox(height: 8),
                              ...(summary?.bullets ?? const []).map((b) => Padding(
                                    padding: const EdgeInsets.only(bottom: 9),
                                    child: GlassCard(
                                      radius: 15,
                                      padding: const EdgeInsets.all(11),
                                      child: Row(
                                        crossAxisAlignment: CrossAxisAlignment.start,
                                        children: [
                                          Icon(Icons.auto_awesome_rounded, size: 15, color: p.purple),
                                          const SizedBox(width: 8),
                                          Expanded(
                                            child: SelectableText(
                                              b,
                                              style: TextStyle(color: p.textPrimary, fontSize: 13.2, height: 1.42),
                                            ),
                                          ),
                                        ],
                                      ),
                                    ),
                                  )),
                            ],
                          ),
                        ),
                      )
                    else if (seg == 1)
                      Expanded(
                        child: Column(
                          children: [
                            // 1-tap Prompt Chips
                            SizedBox(
                              height: 32,
                              child: ListView(
                                scrollDirection: Axis.horizontal,
                                children: const [
                                  'Summarize in 5 bullets',
                                  'Explain simply',
                                  'Summarize in Hindi',
                                  'Key facts & numbers',
                                  'Quiz me (3 Qs)',
                                ].map((preset) {
                                  return Padding(
                                    padding: const EdgeInsets.only(right: 6),
                                    child: GestureDetector(
                                      onTap: () => sendPrompt(preset, setSheetState),
                                      child: Container(
                                        padding: const EdgeInsets.symmetric(horizontal: 11),
                                        alignment: Alignment.center,
                                        decoration: BoxDecoration(
                                          borderRadius: BorderRadius.circular(999),
                                          color: p.accent.withValues(alpha: p.dark ? 0.18 : 0.11),
                                          border: Border.all(color: p.accent.withValues(alpha: 0.32)),
                                        ),
                                        child: Text(preset, style: TextStyle(color: p.textPrimary, fontSize: 11.5, fontWeight: FontWeight.w600)),
                                      ),
                                    ),
                                  );
                                }).toList(),
                              ),
                            ),
                            const SizedBox(height: 8),
                            Expanded(
                              child: messages.isEmpty
                                  ? Center(
                                      child: Text(
                                        'Ask anything about "${article?.title ?? 'this page'}"\n(${controller.aiProvider.label})',
                                        textAlign: TextAlign.center,
                                        style: TextStyle(color: p.textTertiary, fontSize: 13),
                                      ),
                                    )
                                  : ListView.builder(
                                      itemCount: messages.length + (thinking ? 1 : 0),
                                      itemBuilder: (_, idx) {
                                        if (idx == messages.length) {
                                          return Padding(
                                            padding: const EdgeInsets.symmetric(vertical: 8),
                                            child: Row(
                                              children: [
                                                SizedBox(width: 16, height: 16, child: CircularProgressIndicator(strokeWidth: 2, color: p.purple)),
                                                const SizedBox(width: 9),
                                                Text('Thinking…', style: TextStyle(color: p.textSecondary, fontSize: 12.5)),
                                              ],
                                            ),
                                          );
                                        }
                                        final m = messages[idx];
                                        return Align(
                                          alignment: m.isUser ? Alignment.centerRight : Alignment.centerLeft,
                                          child: Container(
                                            margin: const EdgeInsets.only(bottom: 8),
                                            padding: const EdgeInsets.all(11),
                                            constraints: const BoxConstraints(maxWidth: 460),
                                            decoration: BoxDecoration(
                                              borderRadius: BorderRadius.circular(16),
                                              color: m.isUser
                                                  ? p.accent.withValues(alpha: 0.88)
                                                  : (p.dark ? Colors.white.withValues(alpha: 0.08) : const Color(0xFF0F172A).withValues(alpha: 0.06)),
                                            ),
                                            child: SelectableText(
                                              m.text,
                                              style: TextStyle(
                                                color: m.isUser ? Colors.white : p.textPrimary,
                                                fontSize: 13.2,
                                                height: 1.44,
                                              ),
                                            ),
                                          ),
                                        );
                                      },
                                    ),
                            ),
                            const SizedBox(height: 8),
                            Row(
                              children: [
                                Expanded(
                                  child: Container(
                                    height: 42,
                                    padding: const EdgeInsets.symmetric(horizontal: 12),
                                    decoration: BoxDecoration(
                                      borderRadius: BorderRadius.circular(999),
                                      color: p.dark ? Colors.white.withValues(alpha: 0.07) : const Color(0xFF0F172A).withValues(alpha: 0.05),
                                      border: Border.all(color: p.separator),
                                    ),
                                    child: TextField(
                                      controller: promptCtrl,
                                      style: TextStyle(color: p.textPrimary, fontSize: 13.8),
                                      textInputAction: TextInputAction.send,
                                      onSubmitted: (v) => sendPrompt(v, setSheetState),
                                      decoration: InputDecoration(
                                        hintText: 'Ask about this webpage…',
                                        hintStyle: TextStyle(color: p.textTertiary, fontSize: 13.5),
                                        border: InputBorder.none,
                                        isDense: true,
                                      ),
                                    ),
                                  ),
                                ),
                                const SizedBox(width: 8),
                                GlassIconButton(
                                  icon: Icons.send_rounded,
                                  size: 42,
                                  iconSize: 19,
                                  accent: true,
                                  onTap: thinking ? null : () => sendPrompt(promptCtrl.text, setSheetState),
                                ),
                              ],
                            ),
                          ],
                        ),
                      )
                    else
                      Flexible(
                        child: SingleChildScrollView(
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Text('AI PROVIDER', style: TextStyle(color: p.textSecondary, fontSize: 11, fontWeight: FontWeight.w700, letterSpacing: 0.5)),
                              const SizedBox(height: 8),
                              Wrap(
                                spacing: 7,
                                runSpacing: 7,
                                children: AiProvider.values.map((prov) {
                                  final sel = selProvider == prov;
                                  return GestureDetector(
                                    onTap: () => setSheetState(() {
                                      selProvider = prov;
                                      if (modelCtrl.text.trim().isEmpty && prov.defaultModel.isNotEmpty) {
                                        modelCtrl.text = prov.defaultModel;
                                      }
                                    }),
                                    child: Container(
                                      padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
                                      decoration: BoxDecoration(
                                        borderRadius: BorderRadius.circular(999),
                                        color: sel ? p.purple : p.glass.withValues(alpha: 0.65),
                                        border: Border.all(color: sel ? Colors.white38 : p.separator),
                                      ),
                                      child: Text(
                                        prov.label,
                                        style: TextStyle(
                                          color: sel ? Colors.white : p.textPrimary,
                                          fontSize: 12.2,
                                          fontWeight: sel ? FontWeight.w700 : FontWeight.w500,
                                        ),
                                      ),
                                    ),
                                  );
                                }).toList(),
                              ),
                              const SizedBox(height: 8),
                              Text(selProvider.subtitle, style: TextStyle(color: p.textSecondary, fontSize: 12)),
                              if (selProvider != AiProvider.offline) ...[
                                const SizedBox(height: 12),
                                if (selProvider != AiProvider.ollama) ...[
                                  TextField(
                                    controller: keyCtrl,
                                    obscureText: true,
                                    style: TextStyle(color: p.textPrimary, fontSize: 13.5),
                                    decoration: InputDecoration(
                                      labelText: '${selProvider.label} API Key (stored locally only)',
                                      labelStyle: TextStyle(color: p.textSecondary),
                                      border: OutlineInputBorder(borderRadius: BorderRadius.circular(14)),
                                    ),
                                  ),
                                  const SizedBox(height: 10),
                                ],
                                TextField(
                                  controller: modelCtrl,
                                  style: TextStyle(color: p.textPrimary, fontSize: 13.5),
                                  decoration: InputDecoration(
                                    labelText: 'Model Name (default: ${selProvider.defaultModel})',
                                    labelStyle: TextStyle(color: p.textSecondary),
                                    border: OutlineInputBorder(borderRadius: BorderRadius.circular(14)),
                                  ),
                                ),
                                if (selProvider == AiProvider.openai || selProvider == AiProvider.ollama) ...[
                                  const SizedBox(height: 10),
                                  TextField(
                                    controller: endpointCtrl,
                                    style: TextStyle(color: p.textPrimary, fontSize: 13.5),
                                    decoration: InputDecoration(
                                      labelText: selProvider == AiProvider.ollama
                                          ? 'Ollama Endpoint (default: http://localhost:11434/api/chat)'
                                          : 'Custom OpenAI-Compatible Endpoint (optional)',
                                      labelStyle: TextStyle(color: p.textSecondary),
                                      border: OutlineInputBorder(borderRadius: BorderRadius.circular(14)),
                                    ),
                                  ),
                                ],
                              ],
                              const SizedBox(height: 14),
                              SizedBox(
                                width: double.infinity,
                                child: TintedGlassButton(
                                  label: 'Save AI Settings',
                                  icon: Icons.check_rounded,
                                  color: p.purple,
                                  onTap: () async {
                                    await controller.saveAiConfig(
                                      provider: selProvider,
                                      apiKey: keyCtrl.text,
                                      modelName: modelCtrl.text,
                                      customEndpoint: endpointCtrl.text,
                                    );
                                    onToast('Aurex AI set to ${selProvider.label} ✓');
                                    setSheetState(() => seg = 1);
                                  },
                                ),
                              ),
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
    );
  } finally {
    promptCtrl.dispose();
    keyCtrl.dispose();
    modelCtrl.dispose();
    endpointCtrl.dispose();
  }
}
