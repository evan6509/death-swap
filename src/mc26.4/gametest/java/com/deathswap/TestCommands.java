package com.deathswap;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.Suggestions;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.ParseContext;
import net.minecraft.commands.ServerPlayerSuggestionContext;
import net.minecraft.server.permissions.PermissionSet;

import java.util.concurrent.CompletableFuture;

record TestCommands(Commands commands) {
    int execute(String command, CommandSourceStack source) throws CommandSyntaxException {
        return commands.parseBox().parse(command, ParseContext.of(source)).unpack()
                .executeAll(source, (context, success, result) -> {});
    }

    CompletableFuture<Suggestions> suggestions(String prefix, CommandSourceStack source) throws CommandSyntaxException {
        var context = new ServerPlayerSuggestionContext(source.getPlayerOrException()) {
            @Override public PermissionSet permissions() { return source.permissions(); }
        };
        return commands.suggestionBox().parse(prefix, context).computeSuggestions();
    }
}
