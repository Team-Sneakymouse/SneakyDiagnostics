package com.teamsneakymouse.sneakydiagnostics;

import java.util.List;
import java.util.Objects;

import org.bukkit.command.Command;
import org.bukkit.command.CommandException;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginIdentifiableCommand;
import org.bukkit.command.TabCompleter;
import org.bukkit.plugin.Plugin;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/**
 * A command that behaves as if plugin.yml defined it, for a Paper plugin (Paper ignores commands in paper-plugin.yml).
 * It keeps what Paper's own {@code BasicCommand} loses: the label that was typed, the usage message, the empty first
 * argument when completing, and which plugin wins a label that two of them want.
 *
 * <p>The original is {@code com.sneakyutils.util.ExecutorCommand} in SneakyUtils. A plugin that doesn't depend on SneakyUtils
 * carries a copy of this file with only the package changed: make a fix in the original first. It is Java because some of
 * those plugins have no Kotlin.
 */
@NullMarked
public final class ExecutorCommand extends Command implements PluginIdentifiableCommand {

    private final Plugin plugin;
    private final CommandExecutor executor;
    private final @Nullable TabCompleter completer;

    private ExecutorCommand(Plugin plugin, String name, List<String> aliases, @Nullable String permission,
                            String description, String usage, CommandExecutor executor,
                            @Nullable TabCompleter completer) {
        super(name, description, usage, aliases);
        setPermission(permission);
        this.plugin = plugin;
        this.executor = Objects.requireNonNull(executor, () -> "No executor for /" + name + " yet");
        this.completer = completer;
    }

    /**
     * Call first thing in onEnable, once per command and in the order of the old plugin.yml: Paper registers plugin.yml
     * commands right before onEnable, and the order decides who gets a label that two commands want. The first one keeps
     * its name; an alias goes to a later command that has it as its name. A second call for the same name doesn't replace
     * the first one's executor, except behind the {@code plugin:} forms.
     *
     * <p>Mind the order of {@code permission}, {@code description} and {@code usage}: nothing notices when two are swapped.
     *
     * @param permission null for everyone; "a;b" when either is enough
     * @param usage      shown when the executor returns false, with {@code <command>} replaced by the label; "" for nothing
     * @param executor   the plugin itself for a command that had no setExecutor. For a handler that onEnable creates later,
     *                   pass a lambda that looks it up when it runs. A lambda is no TabCompleter, so if the handler is one,
     *                   pass a second lambda as the completer
     * @param completer  asked first. When it is null or returns null, the executor is asked if it is a TabCompleter too, and
     *                   otherwise online players' names are suggested
     */
    public static void register(Plugin plugin, String name, List<String> aliases, @Nullable String permission,
                                String description, String usage, CommandExecutor executor,
                                @Nullable TabCompleter completer) {
        plugin.getServer().getCommandMap().register(plugin.getName(),
            new ExecutorCommand(plugin, name, aliases, permission, description, usage, executor, completer));
    }

    @Override
    public boolean execute(CommandSender sender, String label, String[] args) {
        if (!plugin.isEnabled()) {
            throw new CommandException("Cannot execute command '" + label + "' in plugin " + pluginName()
                + " - plugin is disabled.");
        }
        if (!testPermission(sender)) return true;
        boolean done;
        try {
            done = executor.onCommand(sender, this, label, args);
        } catch (Throwable t) {
            throw new CommandException("Unhandled exception executing command '" + label + "' in plugin " + pluginName(), t);
        }
        if (!done && !getUsage().isEmpty()) {
            for (String line : getUsage().replace("<command>", label).split("\n")) sender.sendMessage(line);
        }
        return done;
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String label, String[] args) {
        try {
            List<String> found = completer == null ? null : completer.onTabComplete(sender, this, label, args);
            if (found == null && executor instanceof TabCompleter own) found = own.onTabComplete(sender, this, label, args);
            return found == null ? super.tabComplete(sender, label, args) : found;
        } catch (Throwable t) {
            // Paper handles only a CommandException here
            throw new CommandException("Unhandled exception during tab completion for command '/" + label + " "
                + String.join(" ", args) + "' in plugin " + pluginName(), t);
        }
    }

    private String pluginName() {
        return plugin.getPluginMeta().getDisplayName();
    }

    @Override
    public Plugin getPlugin() {
        return plugin;
    }
}
