# Build in public

Things that really happened while building OpenComs, taken from the project's own notes and measurements. The short version fits X; the long one is for LinkedIn, Threads (cut it in two) or a comment under the short one.

The headline numbers were measured once or a few times on one computer. Keep that in the text.

## 1. 34 seconds to say who you are

card: `speed`

```x
I asked Codex "Who are you?" through my app. It took 34 seconds.

It was thinking as hard as it could, reading its own manual and searching the web to find out who it is.

Now it takes 4.4 seconds. Same computer, one test each.
```

```linkedin
I asked an AI agent "Who are you?" through the app I'm building. The answer took 34 seconds.

So I looked at what it did in that time. It started from zero for my message. It was set to think as hard as it can, for every question. Then it read its own documentation and searched the web, to find out who it is.

Two changes helped. The agent now stays open between messages, and easy questions get a short think while real work still gets the long one.

The same question now takes 4.4 seconds, and the next one 2.7. That's one test on my own computer, so your numbers will differ.
```

## 2. The watch that ignored me

card: `charger`

```x
Bug report from me, to me: "Requests only show on the phone, never on the watch."

The watch had received every one of them. It was on its charger, and Wear OS keeps a watch quiet when nobody's wearing it.

Now it buzzes when you put it on.
```

```linkedin
I was sure I had a bug. When an AI agent needed my OK, the request showed on my phone and never on my watch.

The log said the watch had received every single one. It was sitting on its charger, and Wear OS keeps a watch silent when nobody is wearing it. Which is sensible.

So the fix was a different one: when you put the watch on, it tells you what's still waiting.

I now test the watch app on my wrist.
```

Hold until the buzz after putting the watch on has been seen working.

## 3. The first word

card: `first-word`

```x
For a while, my app on Windows sent the agent only the first word of whatever I said.

"What's on my calendar today?" arrived as "What's".
```

```linkedin
An early version of my app had a wonderful bug on Windows. Whatever I said to the agent, only the first word arrived.

"What's on my calendar today?" became "What's".

The tests ran on Linux and all passed. Now they run on Windows too, because that's where I use it.
```

## 4. The first real setup failed

card: `setup-failed`

```x
First real try at pairing my phone with my computer: failed.

The code held my VPN's address, and Windows blocked the port anyway.

Now both sides call out to a relay instead, so there are no ports to open.
```

```linkedin
The first time I set up my own app for real, it didn't work.

The code on my screen contained the address of my VPN, which my phone couldn't reach. If it had been the right address, the Windows firewall would have blocked it.

I didn't want to answer that with a troubleshooting page, so the design changed. Phone and computer both connect outwards to a small relay in the middle. No ports, no firewall rules, no "are you on the same Wi-Fi?". Messages are encrypted between the two ends, so the relay can't read them.
```

## 5. I deleted the mascots

card: `mascots`

```x
My app had a cast of cute characters, one per AI.

Then I opened it as a new user and had no idea who anyone was.

All of them are gone. Claude is called Claude.
```

```linkedin
The first version of my app gave every AI agent a character. Names, faces, moods.

Then I went through the setup like somebody who had never seen it. The first screen asked me to choose between people I had never met. I only wanted Claude.

So the whole cast went. Agents appear under their own names, and the first screen now asks which ones you already use.

It was fun to make and I don't miss it.
```

## 6. Eighteen thousand tokens

no picture

```x
I sent Grok a two-word message through my app. It read about 18,000 tokens first.

Its tool was loading my entire setup from another agent, every time. Skipping that brought it to 11,500.

Check what your agents read before they read you.
```

## 7. Writing for a wrist

picture: `1-talk`

```x
A watch shows about 15 words at once.

So every agent in OpenComs gets told: this person is on a watch, start with the answer.

"Two things left today" beats "Great question! Let's take a look at your calendar."
```

```linkedin
A watch shows about 15 words at once, and an AI likes to start with a paragraph about your question.

So OpenComs tells every agent the same thing: this person is on a watch, start with the answer. The rest waits behind a "More" button, and on the phone.

"Two things left today: a dentist visit at 3, and dinner with Sam at 7."

I've started to want that from every screen, and from most meetings.
```

## 8. Built with the thing it's for

film: your screen with several agents working, private things covered

Hold until you're happy to say how much of the code AI wrote. About three in four commits up to December 26 name Claude as co-author.

```x
OpenComs is built mostly by AI agents. I decide what it should do, try it on my own wrist, and send it back.

Which is how I found out how often an agent waits for a yes while I'm in another room.
```

```linkedin
Most of the code in OpenComs was written by AI agents. I decide what it should do, use it on my own phone and watch, and send things back when they're wrong.

What I've learned so far:

Agents are fast at writing and happy to call something finished. "Works on a real watch" is a different sentence from "all tests pass", so we keep a list of what nobody has tried yet.

Several at once need one place where everything comes together. One agent merges, the others hand their work to it.

And they stop to ask me things all day, mostly when I'm not there. That's the problem the app is for.
```

## 9. What's still bad

no picture

```x
Honest list for OpenComs today:

- Installing on the watch takes a computer and patience
- Your computer has to stay on
- Tested on Galaxy watches only
- No iPhone

Starting at the top.
```

## Weekly update, to fill in

Use real things only. Three lines are enough.

```x
OpenComs this week:

+ [what you can do now that you couldn't before]
+ [what got faster or simpler]
- [what broke, or is still bad]

Next: [one thing]
```
