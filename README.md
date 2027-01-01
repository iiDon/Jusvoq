<p align="center"><img src="brand/jusvoq/png/dark/icon-192.png" width="88" alt=""></p>
<h1 align="center">Jusvoq</h1>
<p align="center"><b>Available on Android · iOS coming soon</b></p>
<p align="center">Ask out loud. See where to tap. Stay in the app you’re using.</p>
<p align="center"><a href="README.ar.md">العربية</a> · <a href="https://github.com/iiDon/Jusvoq/releases">Download for Android</a> · <a href="#development">Development</a></p>

![Jusvoq sends a demo message, opens YouTube, highlights Screen timeout and asks before uninstalling an app.](docs/images/demo-en.gif)

*Edited Android emulator footage with scripted actions and condensed timing. The pointer and drawings come directly from Jusvoq. The chat runs locally. The uninstall demo stops at confirmation. [Static overview](docs/images/how-en.png).*

![Voice and screen context go to the chosen provider. Jusvoq guides you or operates the phone. Stop a task without ending the call.](docs/images/how-en.png)

<details>
<summary>Arabic and English call screens</summary>

<p align="center">
  <img src="docs/images/english.png" width="32%" alt="English call screen in light mode">
  &nbsp;&nbsp;
  <img src="docs/images/arabic.png" width="32%" alt="Arabic call screen in dark mode">
</p>

</details>

Jusvoq is a Kotlin voice assistant for Android 11 and newer. Start a call, leave the app and ask for help in English or Arabic. A compact overlay keeps the session within reach. Jusvoq connects directly to the model provider you choose. There is no Jusvoq server.

### First call

1. Install the signed APK from [Releases](https://github.com/iiDon/Jusvoq/releases). Check the download against the attached SHA256SUMS.txt.
2. Choose **Continue with ChatGPT** to use your ChatGPT plan without an API key, or **Connect a model** to enter your own provider key. Start with Gemini Live for native streaming voice. Provider availability, quotas and charges apply.
3. Allow microphone access and enable the Jusvoq accessibility service if you trust it to read and operate your screen. The setup button opens the closest accessibility page your phone offers. If Jusvoq says screen access is on but not started, turn it off and on again there. Android may block accessibility for sideloaded apps; the setup screen shows how to allow it. Allow notifications for ongoing call controls.
4. Start a call and try “Show me where to change screen timeout, without changing it.” In Guide mode you tap each step. With phone control enabled, Jusvoq can navigate to the setting and highlight it for you. End the session when finished.

**Optional on Android 13 and later** · In Advanced settings, “Automatically allow notifications” applies to all profiles and is off by default. It lets Jusvoq approve a verified notification prompt when opening another app. Android may still require your tap if the dialog is hidden. This is separate from Jusvoq’s own call notifications. Turning the option off leaves existing grants in place. Manage them in Android Settings.

### Start from anywhere

After setup, you can start a session without opening Jusvoq first:

- **Assistant key or gesture** · In **Settings → Start from anywhere**, tap **Choose assistant** and select Jusvoq as the default digital assistant. On some phones you also need to set the side key to open the digital assistant.
- **Quick Settings tile** · Starts a session, or ends the running one. On Android 13 and later you can add it from the same place in Settings. On older versions, edit Quick Settings and add it there.
- **App icon** · Touch and hold the Jusvoq icon, then tap **Start talking**.

If the phone is locked, you unlock it first. If a setup step is missing, Jusvoq opens and shows it.

### Read-only sessions

Open **Settings → Advanced settings → Session mode** and save your choice. The mode applies to every profile until you change it.

- **Preview only** explains the proposed steps, uncertainties and sensitive decisions. The model can read accessible screen text across apps.
- **One app only** gives text-based guidance in a selected app. Start the call, then open that app yourself. Reading pauses if the assistant cannot verify the active window, including when a keyboard, notification shade or second app is visible. Some devices may block reading more often. If the screen changes before the answer is ready, Jusvoq drops the request and asks you to repeat it.

Both modes disable phone actions, drawing, screenshot sharing, contact lookup and Jusvoq memory. Your requests, which can include audio, and accessible text still go to your provider. A provider may retain that data. Silent profiles show captions. To act, end the call, select **Use profile settings**, start a new call and ask again.

### Make it yours

- Choose spoken replies, captions or silent operation. Over other apps, the assistant’s reply appears at the top under the call island. Your own words appear only in the conversation inside Jusvoq. Silent mode still listens during the call.
- Use guidance to follow along or allow the assistant to operate controls. Switch drawing and screenshots off independently. With models other than Gemini Live, a screenshot goes along only when it helps: you ask how something looks, the screen has parts without readable text, a step failed, or the model asks for one. The pointer shows where Jusvoq presses, types and scrolls. For Back, Home or opening an app it only gives a soft ring. The assistant's reply shows at the top of the screen and follows your phone's font size.
- Save a built-in profile as a new one. Update your copy or save another variant. Credentials stay separate from profiles.
- Choose Gemini, ChatGPT, OpenAI, Claude, Kimi, Qwen or a compatible HTTPS endpoint. Check the model ID, region and tool-calling support. Image input requires a vision-capable model. Chat models rely on Android speech services for voice interaction.

### Use your ChatGPT plan

Jusvoq supports OpenAI’s [Sign in with ChatGPT](https://developers.openai.com/siwc/token-sharing-open-source) for open-source apps. This is a preview, and OpenAI decides which accounts, workspaces and regions can use it.

1. Tap **Continue with ChatGPT** on the setup screen, or choose **ChatGPT** as the provider in Settings.
2. Sign in and allow plan use in your browser. Then tap **Return to Jusvoq**. If you started in Settings, tap **Save**.

**Usage counts against your ChatGPT plan or credits**, and shares its limits with your other apps. **Manage usage** opens ChatGPT settings, where you can set a limit for Jusvoq or disconnect it. The separate **OpenAI** provider uses an API key and is billed by OpenAI for what you use.

OpenAI receives your requests as text, visible screen text, tool results and, unless you turn them off, screenshots. No audio goes to OpenAI: Android speech services turn your voice into text. Jusvoq asks OpenAI not to store responses. It cannot read your ChatGPT conversations. Your sign-in is encrypted on your phone, left out of backups and sent only to OpenAI. Signing out also cancels it at OpenAI, and Jusvoq tells you if that could not be confirmed.

With **Web search** on, the model can look up current facts such as match times, prices, weather and opening hours. The search question goes to OpenAI's search. To suit results to your region, Jusvoq adds your time zone, but no country, city or coordinates. Links are never read aloud. The pages behind an answer appear under it in the app, where you can open them, and their site names appear under the caption over other apps when they fit. Jusvoq does not save them. It is on by default for ChatGPT profiles, and you can turn it off in Settings. Chat models without web search are told to say they cannot look up current facts instead of guessing, and to offer to open the browser. **Preview only** and **One app only** sessions never search. OpenAI decides which models and accounts can use it. This has not been checked with a live account yet.

#### Keep Gemini's voice and plan long tasks with ChatGPT

This is optional and off by default. In a Gemini Live profile, open **Settings → Advanced settings → Long tasks** and choose **Your ChatGPT plan**, then a planner model from your account. Gemini stays the voice of the call and does short steps itself. It hands tasks of about three or more steps, or ones that need reading and comparing, to ChatGPT. You can keep talking while a task runs. Saying “stop”, starting a correction, talking over the assistant, touching the screen or hanging up stops the task.

**With this on, both companies receive data.** Google receives the call as before. During each long task OpenAI also receives the task, up to four of your most recent requests in the call as text, installed app names, visible screen text and, unless you turn them off, screenshots. OpenAI gets no audio. If your plan is signed out, over its limit or offline, the assistant tells you and may do the task itself. Jusvoq shows the reason and does not switch planners by itself. **Preview only** and **One app only** sessions never hand over tasks.

### Choose a model

Select a provider and tap **Change** beside a model to see options for that role. Jusvoq stores the list on your phone. Opening it sends no request to the provider, except for ChatGPT, where it asks OpenAI for the models in your plan. Check which models your account and region support. If your model is missing, choose **Advanced · Enter model ID** and enter the exact ID from your provider. For a custom endpoint, enter the ID directly.

Alpha 29 and later start with Gemini Live 1 for calls and Gemini Helium for planning. Built-in profiles that still use the earlier defaults move to them once. Custom profiles keep their models, and Gemini 4 Live and Gemini 3.8 Flash stay in the list.

### Quick commands

During an active chat session, try **Scroll down**, **Go back**, **Go home**, or **Open Bluetooth settings**. When idle in control mode, Jusvoq handles exact navigation commands locally after receiving typed text or an Android speech transcript. The same permission and control checks apply.

The same works for **Open WhatsApp** (the exact name of one installed app), **Turn on the flashlight**, **Turn up the volume**, **Mute the sound**, **Pause the music**, **Next song**, **Open notifications** and **Show recent apps**. Jusvoq reports the flashlight and volume as Android confirms them. It can send “next song” but cannot confirm that the track changed. Everyday wording works too, such as **Could you turn off Wi-Fi for me?** or **Hey, open YouTube**. Questions and combined requests still go to the model. Gemini Live processes streaming microphone input directly.

**Two or three requests at once:** say **Turn off Wi-Fi and Bluetooth**, **Turn on dark mode and set the volume to 20** or **Turn off Wi-Fi and open WhatsApp**. Jusvoq does them one after the other without a model, names each one and leaves the app or page you asked for in front. It does so only when it understands every part by itself. Anything else, such as a time, a condition or a message, goes to the model as one request. If a part does not work, the rest waits and the model takes over. You can also add to a request for a few seconds: **Turn off Wi-Fi**, then **and Bluetooth**.

**Common switches without a model:** say **Turn off Wi-Fi**, **Turn on dark mode**, **Turn off notifications for Snapchat**, **Put my phone on vibrate** or **Set the brightness to 40 percent**. It works for Wi-Fi, mobile data, Bluetooth, dark mode, Do Not Disturb, battery saver, airplane mode, auto-rotate, night light, location, one app's notifications, the ringer and brightness. Jusvoq opens the Settings page, presses the one switch it knows by name, checks the result and goes back when it can. If the page looks different, the model takes over from there. On Samsung phones it also knows Samsung's names, such as **Turn on eye comfort shield**. They come from [Samsung's manuals](docs/samsung-settings.md) and have not been tried on a Samsung phone yet. Some Android versions ignore presses from apps on some switches, such as airplane mode, Do Not Disturb and brightness on Android 17. Then Jusvoq says so and leaves the page open for you to tap. Silent mode may need Do Not Disturb access, which only you can allow. Chat models need internet, so expect no answers from them after turning it off.

Jusvoq presses only the exact name. If you say “Family” and only “Family trip” is on the screen, nothing is pressed. A search looks further down the list for “Family” first, for about 8 seconds, and offers “Family trip” only when there is no exact match. If the name is not found and the app has its own search on that page, Jusvoq points the assistant to it. In a very long list it does that after two screens.

Requests with a clear number work too: **Set a timer for 10 minutes**, **Timer for an hour and a half**, **Set the volume to 30 percent** or **Max volume**. Jusvoq hands the timer to your clock app and cannot confirm that it is running. **Wake me up at 7 am** sets an alarm the same way. A named timer, an alarm without its part of the day or with a date, a correction or an unclear number goes to the model.

**Repeat my own tasks without a model (off by default):** turn on **Settings → Advanced settings → Remember how my tasks are done**. When a chat model finishes the same request with the same few steps twice, Jusvoq repeats it by itself the next time you say the same sentence. It learns only opening an app or Settings page and then up to three rows, buttons, tabs or switches by their exact names, and only when the screen proves that each press worked. It never learns typing, sending, calls, media, payments, anything that asks for confirmation, questions, or words like “this” and “again”. If a page looks different, the model takes over. After an app, Android or language change it learns again. Say **That's wrong** right after, and it forgets that task. While this is off, Jusvoq mentions it once, after the model did the same learnable request twice in one session. It shows one line, never in a private session, and stores only that it was shown.

**Search and directions in one step:** try **Search YouTube for pasta recipes**, **Search Google for cheap flights to Dubai**, **Find a pharmacy near me** or **Navigate to Riyadh Park**. Jusvoq opens the results or the route in that app, and you pick a result or start the trip yourself. This works for YouTube, Google, Google Maps, the Play Store and X. **Play Fairuz on YouTube** opens the results, and the chat model presses the best match. Jusvoq says that it plays only when the phone's sound really starts. It does not know whether it is the version you meant. **Play Fairuz on Spotify** hands the request to the music app, and Jusvoq tells you whether sound started. If the app shows something else first, such as a welcome or sign-in page, Jusvoq says that it can't see the results yet. The app you name receives your search words. A request with a second task, a correction or an unclear place goes to the model, which can use the same shortcuts and also try them in other apps.

Your phone can answer short questions about itself: **What time is it?**, **What's the date?**, **What's the Hijri date?** (Umm al-Qura calendar), **How much battery is left?**, **Is my phone charging?** and **What's the volume?**. These answers need no model, change nothing and also work in guide mode. A question about another place or day goes to the model. If the volume is at zero, **Unmute the sound** raises it to about 30 percent.

**During a phone call** Jusvoq stops listening, so what you say there is not taken as a request, and carries on after the call. Replies are shown but not read aloud. It shows **Microphone busy** then, and in a Gemini Live session also when another app has the microphone. You can still type. On Android 11 it can take up to a second to notice that a call began or ended.

**Call Mohammed** opens your phone app with the number filled in; you press the call button. **Open my WhatsApp chat with Mohammed** opens that chat and sends nothing. Your phone looks the name up itself and does not send the contact to the model provider. This needs contacts access and one clear match: the full saved name, or a first name that only one contact has, with one number, a default number or a single mobile. Otherwise the request goes to the model as before. Whatever is on the screen, including a number in the phone app, is still shared if you then ask the model something.

Scrolling uses the app's own controls where it offers them, and a swipe otherwise. You can also ask to jump to something further down the page, set a slider such as brightness to a percentage, or use an app's own item actions such as **Archive**. Sensitive ones still ask first.

For other requests, a chat model can start preparing its answer while you finish speaking and send several clear steps at once. Jusvoq acts only after your final words, checks each target again and stops at the first step that fails. Sensitive actions still ask for confirmation.

With a chat model on Android 13 and later, if the phone's speech service supports it, Jusvoq waits less after you finish: about half a second for a complete request your phone handles itself, and about three quarters of a second for other sentences. If your words sound unfinished, such as “and…”, a contact or a timer without its length, it waits a second and a half as before. If you go on after a short pause, the rest joins your request. A spoken reply to a complete sentence can also start sooner, when Jusvoq can still hear you over it. On a speaker Jusvoq first learns from one reply how loud its own voice comes back. It remembers that for the next sessions on the same speaker at the same or a lower volume: two numbers for each place, encrypted on your phone, deleted with **Clear memory** and never saved by One app only or Preview only sessions. It does not work when the reply is too loud next to your voice. If you go on just as it starts, it stops and listens. If you clearly spoke and nothing was understood, Jusvoq asks you once to say it again. When it keeps hearing a TV or other people, it stops sending what it hears and tells you once; say your request again, type or tap the island, and it listens as before. If speech needs the internet and there is none, it tells you once; you can type meanwhile.

To see where the time goes, open **Settings → Advanced settings → Speed of the last request**. It shows times and token counts for the last 20 voice requests with a chat model, never your words. On a ChatGPT plan it also says whether the answer came over one open connection (**WebSocket**) or separate requests (**HTTP**). They stay in memory until the app closes and are never sent. You can copy them.

While the assistant is working, select **Stop task** to interrupt the current operation and keep the call open. Stopping cannot reverse a completed action.

Chat model replies are read by your phone's speech engine. With ChatGPT and GPT-6 models, Jusvoq starts with the first complete sentence while the rest still arrives, but only when OpenAI marks the text as the final answer. If the answer breaks off, or you stop or correct it, the voice stops at once. Jusvoq picks the best installed voice for the app language. With **Voice** replies on, choose another voice or a speed in **Settings**, and listen to a sample first. Voices marked as needing internet send the reply text to the speech service, so Jusvoq never prefers one by itself. If your phone has no offline voice for the language, its own default is used.

With a chat model, tap the call island while a reply is read aloud to stop it and speak. On Android 13 and later you can also just start talking, if the phone's speech service supports it. This works best with a wired, USB or Bluetooth LE headset. On a speaker, including classic Bluetooth, the phone needs echo cancelling, and you may have to speak louder for a moment. If Jusvoq mistakes its own voice for yours twice, it turns this off on the speaker until the session ends.

### Privacy and limits

Accessibility is powerful. During a session, requests can include microphone audio or transcripts, visible text and controls, installed app labels, tool results and screenshots. **Disabling screenshots still allows accessibility text to reach the provider.** With models other than Gemini Live, your unfinished words and the current screen can reach the provider before you finish speaking, even if you then change your mind. One app only and Preview only sessions never do this. Optional contact lookups can expose matching details. Android speech services may process speech remotely. With models other than Gemini Live, Jusvoq tries offline recognition first. If the phone can't do that in your language, it uses the phone's default speech service or Google's, which can send your voice over the internet. On Android 13 and later, Jusvoq keeps its own microphone open while you are not muted and passes sound to the speech service only around the moments someone speaks, if the service supports it. The microphone can also stay open while a reply is read, so you can interrupt it. This avoids the repeated start and stop tones. The sound is held in memory for a few seconds and never saved. Check your providers’ retention policies.

Keys, your ChatGPT sign-in, optional saved memories and remembered tasks are encrypted using Android Keystore. Remembered tasks are never sent to a model. You can delete them one by one in Settings, and **Clear memory** deletes them all. Use a trusted endpoint and a limited key. Keep private screens closed and handle login yourself. Review every confirmation. The assistant can misinterpret a screen or miss a sensitive action. Avoid financial, medical and other high-impact tasks. Secure windows, custom controls and manufacturer settings can limit access.

[Roadmap](ROADMAP.md) · [Contributing](CONTRIBUTING.md)

### Development

Use JDK 21, the Android SDK with platform 37.1, platform-tools and the included Gradle wrapper. On Windows use gradlew.bat.

~~~sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintRelease :app:assembleRelease
~~~

The release build is unsigned by default. Signing material belongs outside the repository.

For the integration suite use a **disposable English Pixel emulator** with an unlocked screen. The suite navigates Settings, takes screenshots and exercises a local confirmation fixture. It uses mock model servers and requires no provider key.

~~~sh
./gradlew -PwithFixture :fixture:installDebug :app:installDebug
python -m pip install websockets
# Grant microphone and notification permissions and enable Jusvoq (debug) in Accessibility.
# Set ANDROID_SERIAL if more than one device is attached. Put adb on PATH.
python tools/e2e.py
~~~

With the same fixture installed, select **Preview only** and run `python tools/read_only_e2e.py preview`. Then select **One app only → Settings** and run `python tools/read_only_e2e.py private`. These tests send deliberately disallowed calls through a local WebSocket and verify the responses. Restore the regular profile mode before running the control suite.

For accessibility, run `python tools/a11y_audit.py` on the same emulator with the debug build only. It opens setup, profiles, settings, a synthetic call and its error in English and Arabic at default size, 200% font at 320 dp (portrait and landscape), and dark mode with animations off. It counts targets under 48 dp, unlabeled controls, focus order breaks, cut or overlapping text and Latin model IDs outside a bidi isolate, then restores the emulator defaults. Add `--config landscape`, `--config compact` (320 dp wide) or `--config large` (200% font) to check one change at a time. `python tools/talkback_traversal.py` walks setup and the call screen with real TalkBack and accepts the same `--config` values; it cannot walk Settings, which blocks screenshots (FLAG_SECURE).

See [Android sources](app/src/main/java/app/jusvoq/android). MainActivity and PreferencesScreen manage Compose UI. CallService owns the foreground session. AssistantInstructions shares behavioral rules across Live, chat and planning. Agent and PhoneControl execute tools against fresh screen state. Tests cover prompt combinations, protocol adapters, profiles and command handling. Mock tests do not measure live model accuracy.

### Credits

Released under the [MIT license](LICENSE). [Inter and Tajawal](app/src/main/assets/licenses) are distributed under the SIL Open Font License.
