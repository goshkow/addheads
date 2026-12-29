# AddHeads

[English](#english) | [Русский](#русский)

## English

AddHeads is a Paper/Purpur plugin that adds player heads to chat, automatically prepends them to the in-game player list name, and exposes a reusable API for other plugins.

### What It Does

AddHeads does not take over chat formatting. It waits until another plugin finishes building the final chat component, then prepends the player's head while preserving colors, links, hover events, click events, and existing formatting.

For the in-game player list, AddHeads prepends the head automatically through Paper's `playerListName(Component)` API. No manual placeholder insertion is required for the default player-list path.

AddHeads also exposes a public API and PlaceholderAPI outputs so other plugins can request heads, textures, separators, and export formats directly.

### Features

- chat head rendering using Adventure components
- automatic player-list head insertion
- public Bukkit service API for other plugins
- PlaceholderAPI integration with multiple export formats
- shared skin cache with automatic refresh
- SkinsRestorer-aware texture resolution
- Mojang and Paper profile fallbacks
- localized settings GUI
- live config and language reload
- automatic config and language key backfill
- per-player toggles for chat and player-list heads
- update checks from GitHub and Modrinth
- Folia support through region-aware scheduling

### Requirements

- One JAR for Paper, Purpur and Folia, with a minimum server API of `1.21.4`.
- Use the Java version required by your server. The plugin targets Java 21. Paper 26.x and builds from source require JDK 25.
- Native inline heads require Minecraft 1.21.9 or later. On 1.21.4–1.21.8, chat and JSON use ☺ with a player head item on hover. TAB and MiniMessage show ☺.
- To build from source, run `mvn clean verify` with JDK 25.

Optional:

- PlaceholderAPI
- SkinsRestorer
- TAB
- ProtocolLib for per-viewer formatting on Paper/Purpur

### Installation

1. Build or [download AddHeads-1.4.0.jar](https://github.com/goshkow/addheads/releases/download/1.4.0/AddHeads-1.4.0.jar).
2. Stop the server and replace the old AddHeads JAR in `plugins/`. Keep the data folder. On Folia, remove old copies such as 1.2.3 and 1.2.7 which lack the Folia flag.
3. Start or restart the server.
4. Edit `config.yml` and `languages/*.yml` if needed.
5. Use `/hd settings` or `/hd reload` after making changes.

### Commands

```txt
/hd togglechat
/hd toggletab
/hd settings
/hd info
/hd reload
/hd update <latest|github|modrinth>
```

### Permissions

```txt
addhead.togglechat
addhead.toggletab
addhead.settings
addhead.reload
addhead.premium
```

- `addhead.togglechat` allows toggling your own chat heads.
- `addhead.toggletab` allows toggling your own player-list heads.
- `addhead.settings` allows opening the settings GUI.
- `addhead.reload` allows reloading the plugin.
- `addhead.premium` is used when `premium.mode=permission` or `premium.mode=auto_permission`.

### Configuration

Main config: [`src/main/resources/config.yml`](./src/main/resources/config.yml)

Key options:

- `chat`
- `placeholder`
- `tab.enabled`
- `cache-refresh-interval-seconds`
- `formatting.chat-head-spacing`
- `formatting.chat-head-shadow`
- `formatting.tab-head-spacing`
- `formatting.tab-head-shadow`
- `language.file`
- `messages.prefix`
- `update-check.enabled`
- `update-check.interval-hours`
- `premium.*`

Update sources for GitHub and Modrinth are built into the plugin and are not configured in `config.yml`.

When AddHeads starts or reloads, missing config keys are filled from the bundled template without overwriting your existing values.

### Public API

AddHeads registers a Bukkit service for direct integration:

```java
import goshkow.addhead.api.AddHeadsAPI;
import goshkow.addhead.api.AddHeadsProvider;
import goshkow.addhead.api.HeadFormat;
import goshkow.addhead.api.HeadRenderTarget;

AddHeadsProvider api = AddHeadsAPI.provider();
if (api != null) {
    String signedTag = api.getFormattedHead(player, HeadFormat.SIGNED_TAG, api.getDefaultOptions(HeadRenderTarget.TAB));
}
```

Available API models:

- `AddHeadsProvider`
- `AddHeadsAPI`
- `HeadFormat`
- `HeadRenderOptions`
- `HeadRenderTarget`
- `SkinTexture`

Built-in API events:

- `AddHeadsReloadEvent`
- `AddHeadsSkinResolvedEvent`

### PlaceholderAPI

Choose the placeholder that matches the receiving plugin. Expand PlaceholderAPI first, then parse the result.

| Receiver | Placeholder | Result |
| --- | --- | --- |
| Adventure MiniMessage | `%addhead_minimessage%` or `%addhead_chat_minimessage%` | A standard account head by UUID or name. Custom skins can differ from the account skin. |
| TAB | `%addhead_tab%` | Cached skin hash or player identity, followed by the configured spacing. Use `%addhead_tab_signed_tag%` without spacing. |
| JSON component parser | `%addhead_head%` or `%addhead_chat_json%` | A serialized component, including the cached skin when available. |

If you see literal JSON in chat, the receiving plugin is displaying plain text. Use its component or MiniMessage mode, or enable AddHeads chat decoration and omit the placeholder. The built-in chat path preserves item hovers and click actions. The legacy `%addhead_format_signed_tag%` requires a custom parser. TAB's `<head_texture:...>` is specific to TAB.

Core placeholders:

- `%addhead_head%`
- `%addhead_tab%`
- `%addhead_texture_value%`
- `%addhead_texture_signature%`
- `%addhead_texture_hash%`
- `%addhead_skin_ready%`
- `%addhead_tab_visible%`

Format-aware placeholders:

- `%addhead_format_json%`
- `%addhead_format_minimessage%`
- `%addhead_format_signed_tag%`
- `%addhead_format_texture_tag%`
- `%addhead_format_id_tag%`
- `%addhead_format_name_tag%`
- `%addhead_format_texture_value%`
- `%addhead_format_texture_signature%`
- `%addhead_format_texture_hash%`
- `%addhead_format_signed_texture%`
- `%addhead_format_separator%`
- `%addhead_format_skin_ready%`

Target-aware placeholders:

- `%addhead_chat_json%`
- `%addhead_chat_separator%`
- `%addhead_tab_signed_tag%`
- `%addhead_tab_separator%`
- `%addhead_tab_json%`
- `%addhead_tab_minimessage%`

The `chat_*` and `tab_*` forms use the plugin's default spacing and shadow settings for those targets.

### Skin Sources

Rendering reads the cache immediately. A missing skin queues an asynchronous lookup. Up to four lookups run at once with at most 256 waiting. Repeated requests for one UUID share a lookup. Failed lookups keep the last known skin and wait 15 seconds before retrying.

1. SkinsRestorer
2. live Paper player profile
3. Paper profile update lookup
4. Mojang profile/session lookup by player name

### Notes

- AddHeads does not require a resource pack.
- No additional client mods are needed.
- The default player-list head path does not require manual placeholder setup.
- `%addhead_tab%` remains available as an optional export format for custom layouts, but it is not required for the default player-list path.
- `/hd update` queues a download and asks for a chat confirmation (`update`) before the file is copied into `plugins/update`.

### License

This project is distributed under the custom source-available license included in [`LICENSE`](./LICENSE). See [`NOTICE`](./NOTICE) for attribution lines.

## Русский

AddHeads — это плагин для Paper/Purpur, который добавляет головы игроков в чат, автоматически подставляет их в список игроков и отдаёт полноценный API для других плагинов.

### Что делает

AddHeads не перехватывает форматирование чата целиком. Он ждёт, пока другой плагин соберёт финальный компонент сообщения, а затем добавляет голову игрока в начало, не ломая цвета, ссылки, hover-события, click-события и остальное оформление.

Для списка игроков AddHeads автоматически добавляет голову через Paper API `playerListName(Component)`. Для стандартного пути никаких ручных placeholder-настроек не требуется.

Кроме этого, плагин отдаёт публичный API и PlaceholderAPI-форматы, чтобы другие плагины могли получать головы, текстуры, разделители и разные экспортные представления напрямую.

### Возможности

- головы игроков в чате через Adventure components
- автоматическая подстановка головы в список игроков
- публичный Bukkit service API
- PlaceholderAPI с несколькими форматами вывода
- общий кэш скинов с автообновлением
- поддержка SkinsRestorer
- fallback через Paper profile и Mojang profile/session lookup
- локализованное меню настроек
- reload конфига и языков на лету
- автоматическое добавление недостающих ключей в конфиг и языковые файлы
- персональные переключатели для чата и списка игроков
- проверка обновлений через GitHub и Modrinth
- поддержка Folia через регион-осведомлённое планирование

### Требования

- Один JAR для Paper, Purpur и Folia. Минимальная версия API сервера — `1.21.4`.
- Используйте Java, которую требует ваш сервер. Плагин совместим с Java 21. Для Paper 26.x и сборки из исходников нужен JDK 25.
- Встроенные головы в тексте доступны с Minecraft 1.21.9. На 1.21.4–1.21.8 чат и JSON показывают ☺ с подсказкой предмета «Голова игрока» при наведении. В TAB и MiniMessage выводится ☺.
- Для сборки запустите `mvn clean verify` с JDK 25.

Опционально:

- PlaceholderAPI
- SkinsRestorer
- TAB
- ProtocolLib для индивидуального отображения списка игроков на Paper/Purpur

### Установка

1. Соберите или [скачайте AddHeads-1.4.0.jar](https://github.com/goshkow/addheads/releases/download/1.4.0/AddHeads-1.4.0.jar).
2. Остановите сервер и замените старый JAR в `plugins/`. Сохраните папку данных. На Folia уберите старые копии плагина, например 1.2.3 и 1.2.7, в которых нет флага поддержки Folia.
3. Запустите или перезапустите сервер.
4. При необходимости отредактируйте `config.yml` и `languages/*.yml`.
5. После изменений используйте `/hd settings` или `/hd reload`.

### Команды

```txt
/hd togglechat
/hd toggletab
/hd settings
/hd info
/hd reload
/hd update <latest|github|modrinth>
```

### Права

```txt
addhead.togglechat
addhead.toggletab
addhead.settings
addhead.reload
addhead.premium
```

- `addhead.togglechat` — переключение голов в чате для себя.
- `addhead.toggletab` — переключение голов в списке игроков для себя.
- `addhead.settings` — доступ к GUI настроек.
- `addhead.reload` — доступ к reload.
- `addhead.premium` — используется, когда `premium.mode=permission` или `premium.mode=auto_permission`.

### Конфиг

Главный конфиг: [`src/main/resources/config.yml`](./src/main/resources/config.yml)

Основные настройки:

- `chat`
- `placeholder`
- `tab.enabled`
- `cache-refresh-interval-seconds`
- `formatting.chat-head-spacing`
- `formatting.chat-head-shadow`
- `formatting.tab-head-spacing`
- `formatting.tab-head-shadow`
- `language.file`
- `messages.prefix`
- `update-check.enabled`
- `update-check.interval-hours`
- `premium.*`

Update sources for GitHub and Modrinth are built into the plugin and are not configured in `config.yml`.

При старте и reload плагин автоматически добавляет недостающие ключи из встроенного шаблона, не перезаписывая уже заданные значения.

### Публичный API

AddHeads регистрирует Bukkit service для прямой интеграции:

```java
import goshkow.addhead.api.AddHeadsAPI;
import goshkow.addhead.api.AddHeadsProvider;
import goshkow.addhead.api.HeadFormat;
import goshkow.addhead.api.HeadRenderTarget;

AddHeadsProvider api = AddHeadsAPI.provider();
if (api != null) {
    String signedTag = api.getFormattedHead(player, HeadFormat.SIGNED_TAG, api.getDefaultOptions(HeadRenderTarget.TAB));
}
```

Доступные модели API:

- `AddHeadsProvider`
- `AddHeadsAPI`
- `HeadFormat`
- `HeadRenderOptions`
- `HeadRenderTarget`
- `SkinTexture`

События API:

- `AddHeadsReloadEvent`
- `AddHeadsSkinResolvedEvent`

### PlaceholderAPI

Выбирайте плейсхолдер под формат принимающего плагина. Сначала он должен подставить значение из PlaceholderAPI, затем разобрать результат.

| Формат | Плейсхолдер | Результат |
| --- | --- | --- |
| Adventure MiniMessage | `%addhead_minimessage%` или `%addhead_chat_minimessage%` | Голова по UUID или имени. Скин аккаунта может отличаться от скина из SkinsRestorer. |
| TAB | `%addhead_tab%` | Хеш скина из кэша или идентификатор игрока с настроенным отступом. Для вывода без отступа используйте `%addhead_tab_signed_tag%`. |
| Компонент JSON | `%addhead_head%` или `%addhead_chat_json%` | Компонент с данными скина, если они уже в кэше. |

Если в чате виден текст JSON, включите в принимающем плагине разбор компонентов или MiniMessage. Можно также убрать плейсхолдер и включить встроенное оформление чата AddHeads. Оно сохраняет подсказки предметов и обработчики кликов. Старый `%addhead_format_signed_tag%` требует специального парсера. Тег `<head_texture:...>` предназначен для TAB.

Основные плейсхолдеры:

- `%addhead_head%`
- `%addhead_tab%`
- `%addhead_texture_value%`
- `%addhead_texture_signature%`
- `%addhead_texture_hash%`
- `%addhead_skin_ready%`
- `%addhead_tab_visible%`

Форматные placeholders:

- `%addhead_format_json%`
- `%addhead_format_minimessage%`
- `%addhead_format_signed_tag%`
- `%addhead_format_texture_tag%`
- `%addhead_format_id_tag%`
- `%addhead_format_name_tag%`
- `%addhead_format_texture_value%`
- `%addhead_format_texture_signature%`
- `%addhead_format_texture_hash%`
- `%addhead_format_signed_texture%`
- `%addhead_format_separator%`
- `%addhead_format_skin_ready%`

Контекстные placeholders:

- `%addhead_chat_json%`
- `%addhead_chat_separator%`
- `%addhead_tab_signed_tag%`
- `%addhead_tab_separator%`
- `%addhead_tab_json%`
- `%addhead_tab_minimessage%`

Формы `chat_*` и `tab_*` используют дефолтные настройки spacing и shadow для соответствующей цели.

### Источники скинов

При выводе AddHeads сразу читает кэш. Если скина нет, плагин запускает фоновый поиск. Одновременно выполняется до четырёх поисков, в очереди ждут до 256. Запросы для одного UUID объединяются. При сбое плагин сохраняет последний известный скин и откладывает повторную попытку на 15 секунд.

1. SkinsRestorer
2. Текущий профиль игрока на сервере
3. Обновление профиля через Paper
4. Запрос профиля и сессии Mojang по имени игрока

### Примечания

- AddHeads не требует resource pack.
- Дополнительные клиентские моды не нужны.
- Для стандартной подстановки головы в список игроков ничего вручную настраивать не нужно.
- `%addhead_tab%` остаётся как опциональный формат для кастомных раскладок, но для стандартного пути он не обязателен.

### Лицензия

Проект распространяется под кастомной source-available лицензией из [`LICENSE`](./LICENSE). Строки атрибуции находятся в [`NOTICE`](./NOTICE).
