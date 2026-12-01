package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.SubcomposeAsyncImage
import com.example.R
import com.example.music.PlaybackUiState
import com.example.music.PlaylistModel
import com.example.music.Song
import com.example.ui.theme.ArcCyan
import com.example.ui.theme.DeepSpace
import com.example.ui.theme.HairlineBorder
import com.example.ui.theme.PanelElevated
import com.example.ui.theme.PanelSurface
import com.example.ui.theme.SignalCoral
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.VoidObsidian

/**
 * Built-in offline MP3 library screen featuring three views:
 * 1. Songs (all MediaStore audio tracks on device)
 * 2. Liked (Room-backed favorites playable by saying "play my liked songs")
 * 3. Playlists (Room-backed custom playlists playable by saying "play playlist [name]")
 */
@Composable
fun MusicLibraryScreen(
    allSongs: List<Song>,
    likedSongs: List<Song>,
    likedSongIds: Set<Long>,
    playlists: List<PlaylistModel>,
    playbackState: PlaybackUiState,
    onRefreshLibrary: () -> Unit,
    onPlaySongFromList: (List<Song>, Int) -> Unit,
    onPlayLikedSongs: () -> Unit,
    onPlayPlaylist: (PlaylistModel) -> Unit,
    onToggleLike: (Long) -> Unit,
    onCreatePlaylist: (String) -> Unit,
    onDeletePlaylist: (Long) -> Unit,
    onAddSongToPlaylist: (Long, Long) -> Unit,
    onRemoveSongFromPlaylist: (Long, Long) -> Unit,
    onOpenNowPlaying: () -> Unit,
    modifier: Modifier = Modifier
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var searchQuery by remember { mutableStateOf("") }
    var showCreatePlaylistDialog by remember { mutableStateOf(false) }
    var songToAddToPlaylist by remember { mutableStateOf<Song?>(null) }
    var openedPlaylistId by remember { mutableStateOf<Long?>(null) }

    val tabTitles = listOf("Songs (${allSongs.size})", "Liked (${likedSongs.size})", "Playlists (${playlists.size})")

    val filteredSongs = remember(allSongs, searchQuery) {
        if (searchQuery.isBlank()) allSongs
        else {
            val q = searchQuery.trim().lowercase()
            allSongs.filter {
                it.title.lowercase().contains(q) || it.artist.lowercase().contains(q)
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(VoidObsidian, DeepSpace, VoidObsidian)))
    ) {
        // Header Row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = "Offline Audio",
                    style = MaterialTheme.typography.headlineMedium,
                    color = TextPrimary
                )
                Text(
                    text = "MEDIA3 EXOPLAYER • LOCAL STORAGE",
                    style = MaterialTheme.typography.labelSmall,
                    color = ArcCyan
                )
            }
            Row {
                IconButton(
                    onClick = onRefreshLibrary,
                    modifier = Modifier.testTag("rescan_songs_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = "Rescan local audio files",
                        tint = ArcCyan
                    )
                }
                IconButton(
                    onClick = { showCreatePlaylistDialog = true },
                    modifier = Modifier.testTag("create_playlist_icon_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = "Create new playlist",
                        tint = ArcCyan
                    )
                }
            }
        }

        // Tabs: Songs | Liked | Playlists
        TabRow(
            selectedTabIndex = selectedTab,
            containerColor = VoidObsidian,
            contentColor = ArcCyan,
            indicator = { tabPositions ->
                TabRowDefaults.SecondaryIndicator(
                    modifier = Modifier.tabIndicatorOffset(tabPositions[selectedTab]),
                    color = ArcCyan
                )
            }
        ) {
            tabTitles.forEachIndexed { index, title ->
                Tab(
                    selected = selectedTab == index,
                    onClick = {
                        selectedTab = index
                        openedPlaylistId = null
                    },
                    text = {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    selectedContentColor = ArcCyan,
                    unselectedContentColor = TextSecondary,
                    modifier = Modifier.testTag("music_tab_$index")
                )
            }
        }

        // Tab Body
        when (selectedTab) {
            0 -> {
                // SONGS TAB
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search local MP3s or artists...", color = TextMuted) },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, tint = TextMuted) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = ArcCyan,
                        unfocusedBorderColor = HairlineBorder,
                        focusedContainerColor = PanelSurface,
                        unfocusedContainerColor = PanelSurface,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary
                    ),
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 12.dp)
                        .testTag("songs_search_input")
                )

                if (filteredSongs.isEmpty()) {
                    EmptyMusicState(
                        title = if (allSongs.isEmpty()) "No On-Device Audio Found" else "No Matching Tracks",
                        subtitle = if (allSongs.isEmpty()) {
                            "Grant Music & Audio permission in Settings and tap Rescan to load your MP3 files."
                        } else {
                            "Try a different song title or artist name."
                        },
                        actionLabel = if (allSongs.isEmpty()) "Rescan Device" else null,
                        onAction = if (allSongs.isEmpty()) onRefreshLibrary else null
                    )
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        itemsIndexed(filteredSongs, key = { _, song -> song.id }) { index, song ->
                            SongRowCard(
                                song = song,
                                isPlaying = playbackState.currentSong?.id == song.id && playbackState.isPlaying,
                                isLiked = song.id in likedSongIds,
                                onPlay = {
                                    onPlaySongFromList(filteredSongs, index)
                                    onOpenNowPlaying()
                                },
                                onToggleLike = { onToggleLike(song.id) },
                                onAddToPlaylist = { songToAddToPlaylist = song }
                            )
                        }
                    }
                }
            }

            1 -> {
                // LIKED SONGS TAB
                if (likedSongs.isEmpty()) {
                    EmptyMusicState(
                        title = "No Liked Songs Yet",
                        subtitle = "Tap the heart on any track or say \"Hey Jarvis, like this song\" while listening."
                    )
                } else {
                    Column(modifier = Modifier.weight(1f)) {
                        Button(
                            onClick = {
                                onPlayLikedSongs()
                                onOpenNowPlaying()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = ArcCyan, contentColor = VoidObsidian),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 12.dp)
                                .height(48.dp)
                                .testTag("play_all_liked_button")
                        ) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Play All Liked (${likedSongs.size})")
                        }

                        LazyColumn(
                            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            itemsIndexed(likedSongs, key = { _, song -> song.id }) { index, song ->
                                SongRowCard(
                                    song = song,
                                    isPlaying = playbackState.currentSong?.id == song.id && playbackState.isPlaying,
                                    isLiked = true,
                                    onPlay = {
                                        onPlaySongFromList(likedSongs, index)
                                        onOpenNowPlaying()
                                    },
                                    onToggleLike = { onToggleLike(song.id) },
                                    onAddToPlaylist = { songToAddToPlaylist = song }
                                )
                            }
                        }
                    }
                }
            }

            2 -> {
                // PLAYLISTS TAB
                val openedPlaylist = playlists.find { it.id == openedPlaylistId }
                if (openedPlaylist != null) {
                    // Playlist Detail View
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 12.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                TextButton(onClick = { openedPlaylistId = null }) {
                                    Text("< Back to Playlists", color = ArcCyan)
                                }
                                Text(
                                    text = openedPlaylist.name,
                                    style = MaterialTheme.typography.headlineMedium,
                                    color = TextPrimary
                                )
                                Text(
                                    text = "${openedPlaylist.songs.size} tracks • Say \"Play playlist ${openedPlaylist.name}\"",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = TextSecondary
                                )
                            }
                            if (openedPlaylist.songs.isNotEmpty()) {
                                Button(
                                    onClick = {
                                        onPlayPlaylist(openedPlaylist)
                                        onOpenNowPlaying()
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = ArcCyan, contentColor = VoidObsidian)
                                ) {
                                    Icon(Icons.Filled.PlayArrow, contentDescription = "Play playlist")
                                    Text("Play")
                                }
                            }
                        }

                        if (openedPlaylist.songs.isEmpty()) {
                            EmptyMusicState(
                                title = "Playlist Is Empty",
                                subtitle = "Go to the Songs tab and tap the playlist+ icon on any track to add it here."
                            )
                        } else {
                            LazyColumn(
                                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 6.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                itemsIndexed(openedPlaylist.songs, key = { _, song -> song.id }) { idx, song ->
                                    SongRowCard(
                                        song = song,
                                        isPlaying = playbackState.currentSong?.id == song.id && playbackState.isPlaying,
                                        isLiked = song.id in likedSongIds,
                                        onPlay = {
                                            onPlaySongFromList(openedPlaylist.songs, idx)
                                            onOpenNowPlaying()
                                        },
                                        onToggleLike = { onToggleLike(song.id) },
                                        onAddToPlaylist = null,
                                        onRemove = { onRemoveSongFromPlaylist(openedPlaylist.id, song.id) }
                                    )
                                }
                            }
                        }
                    }
                } else {
                    // Playlists List
                    Column(modifier = Modifier.weight(1f)) {
                        Button(
                            onClick = { showCreatePlaylistDialog = true },
                            colors = ButtonDefaults.buttonColors(containerColor = PanelElevated, contentColor = ArcCyan),
                            border = BorderStroke(1.dp, HairlineBorder),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 12.dp)
                                .height(48.dp)
                                .testTag("new_playlist_button")
                        ) {
                            Icon(Icons.Filled.Add, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Create New Playlist")
                        }

                        if (playlists.isEmpty()) {
                            EmptyMusicState(
                                title = "No Playlists Created",
                                subtitle = "Create local Room playlists like \"Workout\" or \"Chill\" and play them hands-free."
                            )
                        } else {
                            LazyColumn(
                                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 6.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                items(playlists, key = { it.id }) { playlist ->
                                    Card(
                                        colors = CardDefaults.cardColors(containerColor = PanelSurface),
                                        border = BorderStroke(1.dp, HairlineBorder),
                                        shape = MaterialTheme.shapes.medium,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { openedPlaylistId = playlist.id }
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.padding(14.dp)
                                        ) {
                                            Box(
                                                contentAlignment = Alignment.Center,
                                                modifier = Modifier
                                                    .size(48.dp)
                                                    .clip(RoundedCornerShape(12.dp))
                                                    .background(ArcCyan.copy(alpha = 0.14f))
                                            ) {
                                                Icon(
                                                    imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                                                    contentDescription = null,
                                                    tint = ArcCyan
                                                )
                                            }
                                            Spacer(modifier = Modifier.width(14.dp))
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = playlist.name,
                                                    style = MaterialTheme.typography.titleMedium,
                                                    color = TextPrimary
                                                )
                                                Text(
                                                    text = "${playlist.songs.size} tracks",
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    color = TextSecondary
                                                )
                                            }
                                            IconButton(
                                                onClick = {
                                                    onPlayPlaylist(playlist)
                                                    if (playlist.songs.isNotEmpty()) onOpenNowPlaying()
                                                }
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Filled.PlayArrow,
                                                    contentDescription = "Play ${playlist.name}",
                                                    tint = ArcCyan
                                                )
                                            }
                                            IconButton(onClick = { onDeletePlaylist(playlist.id) }) {
                                                Icon(
                                                    imageVector = Icons.Filled.DeleteOutline,
                                                    contentDescription = "Delete ${playlist.name}",
                                                    tint = TextMuted
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Dialog: Create Playlist
    if (showCreatePlaylistDialog) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showCreatePlaylistDialog = false },
            containerColor = PanelSurface,
            title = { Text("New Offline Playlist", color = TextPrimary) },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    placeholder = { Text("e.g. Workout, Drive, Focus", color = TextMuted) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = ArcCyan,
                        unfocusedBorderColor = HairlineBorder,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary
                    ),
                    modifier = Modifier.testTag("playlist_name_input")
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (name.isNotBlank()) {
                            onCreatePlaylist(name)
                            showCreatePlaylistDialog = false
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ArcCyan, contentColor = VoidObsidian),
                    modifier = Modifier.testTag("confirm_create_playlist_button")
                ) {
                    Text("Create")
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreatePlaylistDialog = false }) {
                    Text("Cancel", color = TextSecondary)
                }
            }
        )
    }

    // Dialog: Add Song to Playlist
    songToAddToPlaylist?.let { targetSong ->
        AlertDialog(
            onDismissRequest = { songToAddToPlaylist = null },
            containerColor = PanelSurface,
            title = { Text("Add \"${targetSong.title}\" to Playlist", color = TextPrimary) },
            text = {
                if (playlists.isEmpty()) {
                    Text(
                        "No playlists yet. Create one first to organize your local songs.",
                        color = TextSecondary
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        playlists.forEach { playlist ->
                            Card(
                                colors = CardDefaults.cardColors(containerColor = PanelElevated),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onAddSongToPlaylist(playlist.id, targetSong.id)
                                        songToAddToPlaylist = null
                                    }
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(12.dp)
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = null, tint = ArcCyan)
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Text(playlist.name, color = TextPrimary)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                if (playlists.isEmpty()) {
                    Button(
                        onClick = {
                            songToAddToPlaylist = null
                            showCreatePlaylistDialog = true
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = ArcCyan, contentColor = VoidObsidian)
                    ) {
                        Text("Create Playlist")
                    }
                } else {
                    TextButton(onClick = { songToAddToPlaylist = null }) {
                        Text("Close", color = ArcCyan)
                    }
                }
            }
        )
    }
}

@Composable
private fun SongRowCard(
    song: Song,
    isPlaying: Boolean,
    isLiked: Boolean,
    onPlay: () -> Unit,
    onToggleLike: () -> Unit,
    onAddToPlaylist: (() -> Unit)?,
    onRemove: (() -> Unit)? = null
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (isPlaying) PanelElevated else PanelSurface
        ),
        border = BorderStroke(
            width = 1.dp,
            color = if (isPlaying) ArcCyan.copy(alpha = 0.65f) else HairlineBorder
        ),
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onPlay)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            SubcomposeAsyncImage(
                model = song.albumArtUri,
                contentDescription = "Album art for ${song.title}",
                contentScale = ContentScale.Crop,
                error = {
                    Image(
                        painter = painterResource(id = R.drawable.img_album_placeholder_1796057490689),
                        contentDescription = null,
                        contentScale = ContentScale.Crop
                    )
                },
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(10.dp))
            )

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (isPlaying) {
                        Icon(
                            imageVector = Icons.Filled.GraphicEq,
                            contentDescription = "Currently playing",
                            tint = ArcCyan,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                    }
                    Text(
                        text = song.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = if (isPlaying) ArcCyan else TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = "${song.artist} • ${formatDuration(song.durationMs)}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            IconButton(onClick = onToggleLike) {
                Icon(
                    imageVector = if (isLiked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                    contentDescription = if (isLiked) "Remove from liked" else "Like song",
                    tint = if (isLiked) SignalCoral else TextMuted
                )
            }

            if (onAddToPlaylist != null) {
                IconButton(onClick = onAddToPlaylist) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.PlaylistAdd,
                        contentDescription = "Add to playlist",
                        tint = TextSecondary
                    )
                }
            }

            if (onRemove != null) {
                IconButton(onClick = onRemove) {
                    Icon(
                        imageVector = Icons.Filled.DeleteOutline,
                        contentDescription = "Remove from playlist",
                        tint = TextMuted
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptyMusicState(
    title: String,
    subtitle: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp)
    ) {
        Icon(
            imageVector = Icons.Filled.LibraryMusic,
            contentDescription = null,
            tint = ArcCyan.copy(alpha = 0.6f),
            modifier = Modifier.size(56.dp)
        )
        Spacer(modifier = Modifier.height(14.dp))
        Text(text = title, style = MaterialTheme.typography.titleLarge, color = TextPrimary)
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = TextSecondary
        )
        if (actionLabel != null && onAction != null) {
            Spacer(modifier = Modifier.height(16.dp))
            Button(
                onClick = onAction,
                colors = ButtonDefaults.buttonColors(containerColor = ArcCyan, contentColor = VoidObsidian)
            ) {
                Text(actionLabel)
            }
        }
    }
}

internal fun formatDuration(durationMs: Long): String {
    val totalSeconds = (durationMs / 1000L).coerceAtLeast(0L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return "%d:%02d".format(minutes, seconds)
}
