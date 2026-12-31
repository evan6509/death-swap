package com.deathswap;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.Suggestions;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;

import java.util.concurrent.CompletableFuture;

record TestCommands(Commands commands) {
    int execute(String command, CommandSourceStack source) throws CommandSyntaxException {
        return commands.getDispatcher().execute(command, source);
    }

    CompletableFuture<Suggestions> suggestions(String prefix, CommandSourceStack source) {
        var dispatcher = commands.getDispatcher();
        return dispatcher.getCompletionSuggestions(dispatcher.parse(prefix, source));
    }
}
