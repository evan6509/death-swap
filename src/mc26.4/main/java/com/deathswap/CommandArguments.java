package com.deathswap;

import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.IntegerArgument;
import net.minecraft.commands.arguments.StringArgument;
import net.minecraft.commands.suggestions.SuggestionContext;
import net.minecraft.commands.suggestions.SuggestionProviders;

final class CommandArguments {
    static RequiredArgumentBuilder<CommandSourceStack, String> additionalPlayers() {
        return Commands.argument("additionalPlayers", StringArgument.greedyString())
                .suggests(SuggestionProviders.serverOnly((server, context, builder) -> SuggestionContext.suggest(
                        context.getSource().onlinePlayerNames(),
                        builder.createOffset(builder.getInput().lastIndexOf(' ') + 1))));
    }

    static ArgumentType<Integer> integer(int min, int max) {
        return IntegerArgument.integer(min, max);
    }
}
