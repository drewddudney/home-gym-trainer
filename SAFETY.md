# Safety

This software turns a motor on and off that can pull harder than you can hold. Please take this page seriously.

## What can go wrong

- The weight comes on when you don't expect it, or doesn't go off when you do.
- The number on the screen isn't the weight on the cable.
- The app, the trainer's own software or the network stops in the middle of a repetition.
- Your trainer has another version of the hardware or software and behaves differently.
- The trainer may pull the cables in hard while it restarts. Keep hands and faces away from the handles until it is done.

## What the app does about it

- It only talks to a trainer whose serial number and motor service it has been set up for. Anything else gets no weight.
- What it may do is in a file on the trainer that the app itself can't change. If that file is missing, damaged or made for something else, there is no weight.
- A new install is read-only. Weight opens step by step, and each step needs proof of the one before.
- A second program on the trainer watches the first one. If the app hangs or dies, it turns the weight off.
- Weight goes off when you pause, skip, end a set or leave the screen, and it is checked that it really went off.
- If the weight can't be proven off, the screen turns red and an alarm sounds, also when the volume is at 0.
- When you hold the handles still for 30 seconds, our trainer lets go of the weight by itself. The app then turns it off and says so.
- The number of pounds that can be set is limited. On a trainer that was just set up the limit is 5 lb, until you raise it. After an update that controls weight in a new way it is 5 lb again.
- The optional watch app can turn weight on too, but only during your own set, and one tap counts once. The trainer decides.

The app does this on our own trainer, the only one it has run on. This public version, its releases and the tool that installs them have only been tried on an emulator. **None of it is a safety system.** A program can't promise that a motor stops.

## Rules we follow and ask you to follow

1. The first tests are done with nobody in the cables.
2. Start with the lowest weight. Two people: one lifts, one stands at the power switch.
3. Know how to cut the power before you turn any weight on, and try it once.
4. Keep children and pets out of the room.
5. Stop at the first odd thing: a noise, a jerk, a number that doesn't fit. Don't "try again to see".
6. Never test a fault with a person holding weight.
7. After every update start with a light set again.
8. Don't replace or update the trainer's own motor service, and don't send messages of your own to the motor board. One of them starts a
   firmware update.
9. Keep the maker's own app installed so that you can go back.

Read the maker's safety instructions for your machine as well. If you aren't sure about any of this, don't connect it to a trainer. The
simulator shows you everything except the pull.
