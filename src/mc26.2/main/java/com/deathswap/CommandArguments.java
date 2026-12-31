package com.deathswap;

import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;

final class CommandArguments {
    static RequiredArgumentBuilder<CommandSourceStack, String> additionalPlayers() {
        return Commands.argument("additionalPlayers", StringArgumentType.greedyString())
                .suggests((context, builder) -> SharedSuggestionProvider.suggest(
                        context.getSource().getOnlinePlayerNames(),
                        builder.createOffset(builder.getInput().lastIndexOf(' ') + 1)));
    }

    static ArgumentType<Integer> integer(int min, int max) {
        return IntegerArgumentType.integer(min, max);
    }
}
